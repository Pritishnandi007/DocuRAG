import puppeteer from 'puppeteer-core';
import path from 'path';

async function runBrowserVerification() {
  console.log('--- Starting Browser UI Verification ---');

  const edgePath = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
  const chromePath = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe';
  const executablePath = edgePath;

  const browser = await puppeteer.launch({
    executablePath,
    headless: 'new',
    defaultViewport: { width: 1280, height: 800 },
    args: ['--no-sandbox', '--disable-setuid-sandbox']
  });

  const page = await browser.newPage();

  // Capture console logs from browser
  page.on('console', msg => console.log('BROWSER CONSOLE:', msg.text()));

  // Listen to network requests/responses
  const capturedResponses = [];
  page.on('response', async (response) => {
    const url = response.url();
    if (url.includes('/api/')) {
    try {
        const text = await response.text();
        capturedResponses.push({
          url,
          status: response.status(),
          data: text.length > 300 ? text.substring(0, 300) + '...' : text
        });
        console.log(`NETWORK ${response.status()} ${url}`);
      } catch (e) {}
    }
  });

  try {
    // 1. Navigate to frontend
    console.log('1. Navigating to http://localhost:3000 ...');
    await page.goto('http://localhost:3000', { waitUntil: 'networkidle0' });

    // Take screenshot of Login page
    const screenshotsDir = 'C:\\Users\\Pritish Nandi\\OneDrive\\Desktop\\pritish\\rag-chatbot\\frontend';
    await page.screenshot({ path: path.join(screenshotsDir, 'ui_login_page.png') });
    console.log('Captured screenshot: ui_login_page.png');

    // 2. Perform Login in UI
    console.log('2. Entering credentials into UI...');
    const testEmail = process.env.TEST_USER_EMAIL || 'test_user@example.com';
    const testPassword = process.env.TEST_USER_PASSWORD || 'TestUserPassword123!';
    await page.type('input[type="email"]', testEmail);
    await page.type('input[type="password"]', testPassword);
    await page.click('button[type="submit"]');

    // Wait for Dashboard view
    console.log('Waiting for Dashboard view...');
    await page.waitForFunction(() => {
      const btns = Array.from(document.querySelectorAll('button'));
      return btns.some(b => b.textContent.includes('Manage Documents'));
    }, { timeout: 10000 });

    await page.screenshot({ path: path.join(screenshotsDir, 'ui_dashboard_empty.png') });
    console.log('Captured screenshot: ui_dashboard_empty.png');

    // 3. Open "Manage Documents" modal
    console.log('3. Clicking "Manage Documents" button...');
    await page.evaluate(() => {
      const btns = Array.from(document.querySelectorAll('button'));
      const btn = btns.find(b => b.textContent.includes('Manage Documents'));
      if (btn) btn.click();
    });
    await new Promise(r => setTimeout(r, 1000));

    // 4. Upload file through the UI file input
    console.log('4. Uploading document through file input...');
    const fileInput = await page.$('input[type="file"]');
    const uploadFilePath = 'C:\\Users\\Pritish Nandi\\OneDrive\\Desktop\\pritish\\rag-chatbot\\backend\\sample_rag_knowledge.txt';
    await fileInput.uploadFile(uploadFilePath);

    // Wait for upload response
    await page.waitForResponse(res => res.url().includes('/api/documents/upload'), { timeout: 20000 });
    console.log('Upload response captured!');
    await new Promise(r => setTimeout(r, 1500));

    await page.screenshot({ path: path.join(screenshotsDir, 'ui_documents_modal.png') });
    console.log('Captured screenshot: ui_documents_modal.png');

    // Close modal
    await page.evaluate(() => {
      const btns = Array.from(document.querySelectorAll('button'));
      const btn = btns.find(b => b.textContent.includes('✕'));
      if (btn) btn.click();
    });
    await new Promise(r => setTimeout(r, 500));

    // 5. Send chat question through the UI
    console.log('5. Typing question into chat input and sending...');
    const chatInput = await page.$('input[placeholder*="Ask a question"]');
    await chatInput.type('Explain what RAG is according to the document');

    const sendBtn = await page.$('button[type="submit"]');
    await sendBtn.click();

    // Wait for chat response from backend
    console.log('Waiting for /api/chat/sessions/.../messages response...');
    await page.waitForResponse(res => res.url().includes('/messages'), { timeout: 20000 });
    await new Promise(r => setTimeout(r, 2000));

    await page.screenshot({ path: path.join(screenshotsDir, 'ui_chat_with_answer.png') });
    console.log('Captured screenshot: ui_chat_with_answer.png');

    // 6. Expand citations if button exists
    console.log('6. Expanding source citations in UI...');
    await page.evaluate(() => {
      const btns = Array.from(document.querySelectorAll('button'));
      const btn = btns.find(b => b.textContent.includes('Grounding Source'));
      if (btn) btn.click();
    });
    await new Promise(r => setTimeout(r, 500));
    await page.screenshot({ path: path.join(screenshotsDir, 'ui_chat_citations_expanded.png') });
    console.log('Captured screenshot: ui_chat_citations_expanded.png');

    console.log('\n--- Network Summary of UI Actions ---');
    capturedResponses.forEach(r => {
      console.log(`[${r.status}] ${r.url}\nPayload snippet: ${r.data}\n`);
    });

  } catch (err) {
    console.error('Verification error:', err);
  } finally {
    await browser.close();
    console.log('Browser verification completed.');
  }
}

runBrowserVerification();

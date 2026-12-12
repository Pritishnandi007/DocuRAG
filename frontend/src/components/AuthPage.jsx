import React, { useState } from 'react';
import { authApi } from '../api';
import { useAuth } from '../context/AuthContext';
import { Bot, Lock, Mail, User, AlertCircle, ArrowRight, CheckCircle, KeyRound, ShieldCheck } from 'lucide-react';

export default function AuthPage() {
  const [mode, setMode] = useState('login'); // 'login' | 'register' | 'forgot'
  const [forgotStep, setForgotStep] = useState(1); // 1 = request code, 2 = verify code & reset password
  const [name, setName] = useState('');
  const [email, setEmail] = useState('');
  const [verificationCode, setVerificationCode] = useState('');
  const [password, setPassword] = useState('');
  const [confirmPassword, setConfirmPassword] = useState('');
  const [error, setError] = useState('');
  const [success, setSuccess] = useState('');
  const [loading, setLoading] = useState(false);

  const { login } = useAuth();

  const resetAllFields = () => {
    setError('');
    setSuccess('');
    setPassword('');
    setConfirmPassword('');
    setVerificationCode('');
  };

  const handleModeChange = (newMode) => {
    setMode(newMode);
    setForgotStep(1);
    resetAllFields();
  };

  const handleRequestCode = async (e) => {
    e.preventDefault();
    setError('');
    setSuccess('');

    if (!email.trim()) {
      setError('Please enter your registered email address.');
      return;
    }

    setLoading(true);
    try {
      const resp = await authApi.forgotPassword(email.trim());
      setSuccess(resp.data?.message || 'Verification code generated! In local development, check your backend console terminal to copy the 6-digit code.');
      setForgotStep(2);
    } catch (err) {
      if (err.response && err.response.data) {
        const d = err.response.data;
        if (d.errors) {
          setError(Object.values(d.errors).join(', '));
        } else if (d.message) {
          setError(d.message);
        } else {
          setError('Failed to request verification code.');
        }
      } else {
        setError('Unable to connect to the backend server.');
      }
    } finally {
      setLoading(false);
    }
  };

  const handleResetPassword = async (e) => {
    e.preventDefault();
    setError('');
    setSuccess('');

    if (!email.trim()) {
      setError('Please enter your registered email address.');
      return;
    }
    if (!verificationCode.trim()) {
      setError('Please enter the 6-digit verification code.');
      return;
    }
    if (!password) {
      setError('Please enter a new password.');
      return;
    }
    if (password.length < 8) {
      setError('Password must be at least 8 characters long.');
      return;
    }
    if (password !== confirmPassword) {
      setError('New passwords do not match. Please verify and try again.');
      return;
    }

    setLoading(true);
    try {
      const resp = await authApi.resetPassword(email.trim(), verificationCode.trim(), password);
      setSuccess(resp.data?.message || 'Password reset successfully! You can now sign in with your new password.');
      setPassword('');
      setConfirmPassword('');
      setVerificationCode('');
    } catch (err) {
      if (err.response && err.response.data) {
        const d = err.response.data;
        if (d.errors) {
          setError(Object.values(d.errors).join(', '));
        } else if (d.message) {
          setError(d.message);
        } else {
          setError('Failed to reset password. Please check your verification code.');
        }
      } else {
        setError('Unable to connect to the backend server.');
      }
    } finally {
      setLoading(false);
    }
  };

  const handleAuthSubmit = async (e) => {
    e.preventDefault();
    setError('');
    setSuccess('');
    setLoading(true);

    try {
      let resp;
      if (mode === 'register') {
        resp = await authApi.register(name, email, password);
      } else {
        resp = await authApi.login(email, password);
      }
      login(resp.data);
    } catch (err) {
      if (err.response && err.response.data) {
        const d = err.response.data;
        if (d.errors) {
          setError(Object.values(d.errors).join(', '));
        } else if (d.message) {
          setError(d.message);
        } else {
          setError('Authentication failed. Please check your inputs.');
        }
      } else {
        setError('Unable to connect to the backend server.');
      }
    } finally {
      setLoading(false);
    }
  };

  return (
    <div style={{
      minHeight: '100vh',
      display: 'flex',
      alignItems: 'center',
      justifyContent: 'center',
      padding: '20px',
      background: 'radial-gradient(ellipse at top, #1e293b 0%, #0b0f19 100%)'
    }}>
      <div style={{
        width: '100%',
        maxWidth: '420px',
        backgroundColor: 'var(--bg-surface)',
        border: '1px solid var(--border-color)',
        borderRadius: '16px',
        padding: '36px',
        boxShadow: '0 25px 50px -12px rgba(0, 0, 0, 0.5)'
      }}>
        <div style={{ textAlign: 'center', marginBottom: '28px' }}>
          <div style={{
            display: 'inline-flex',
            alignItems: 'center',
            justifyContent: 'center',
            width: '54px',
            height: '54px',
            borderRadius: '12px',
            background: mode === 'forgot' ? 'rgba(245, 158, 11, 0.15)' : 'var(--accent-light)',
            color: mode === 'forgot' ? 'var(--warning)' : 'var(--accent)',
            marginBottom: '14px'
          }}>
            {mode === 'forgot' ? <KeyRound size={28} /> : <Bot size={32} />}
          </div>
          <h1 style={{ fontSize: '24px', fontWeight: '700', letterSpacing: '-0.025em' }}>
            {mode === 'forgot' ? (forgotStep === 1 ? 'Recover Password' : 'Set New Password') : 'DocuRAG Assistant'}
          </h1>
          <p style={{ color: 'var(--text-secondary)', fontSize: '14px', marginTop: '6px' }}>
            {mode === 'register' && 'Create an account to start asking your documents'}
            {mode === 'login' && 'Sign in to access your documents and conversations'}
            {mode === 'forgot' && forgotStep === 1 && 'Enter your registered email to request a 6-digit verification code'}
            {mode === 'forgot' && forgotStep === 2 && 'Enter the verification code from your terminal and choose a new password'}
          </p>
        </div>

        {error && (
          <div style={{
            display: 'flex',
            alignItems: 'center',
            gap: '10px',
            padding: '12px',
            borderRadius: '8px',
            background: 'rgba(239, 68, 68, 0.1)',
            border: '1px solid rgba(239, 68, 68, 0.3)',
            color: 'var(--error)',
            fontSize: '13px',
            marginBottom: '20px'
          }}>
            <AlertCircle size={18} style={{ flexShrink: 0 }} />
            <span>{error}</span>
          </div>
        )}

        {success && (
          <div style={{
            display: 'flex',
            alignItems: 'flex-start',
            gap: '10px',
            padding: '12px',
            borderRadius: '8px',
            background: 'rgba(16, 185, 129, 0.1)',
            border: '1px solid rgba(16, 185, 129, 0.3)',
            color: 'var(--success)',
            fontSize: '13px',
            marginBottom: '20px',
            lineHeight: '1.4'
          }}>
            <CheckCircle size={18} style={{ flexShrink: 0, marginTop: '2px' }} />
            <span>{success}</span>
          </div>
        )}

        {/* ── MODE: FORGOT PASSWORD (STEP 1: REQUEST CODE) ── */}
        {mode === 'forgot' && forgotStep === 1 && (
          <form onSubmit={handleRequestCode} style={{ display: 'flex', flexDirection: 'column', gap: '16px' }}>
            <div>
              <label style={{ display: 'block', fontSize: '13px', fontWeight: '500', marginBottom: '6px', color: 'var(--text-secondary)' }}>
                Registered Email Address
              </label>
              <div style={{ position: 'relative' }}>
                <Mail size={18} style={{ position: 'absolute', left: '12px', top: '12px', color: 'var(--text-muted)' }} />
                <input
                  type="email"
                  required
                  placeholder="name@example.com"
                  value={email}
                  onChange={(e) => setEmail(e.target.value)}
                  style={{ width: '100%', padding: '10px 14px 10px 38px', fontSize: '14px' }}
                />
              </div>
            </div>

            <div style={{ fontSize: '12px', color: 'var(--text-muted)', lineHeight: '1.4' }}>
              ℹ️ In local development, the 6-digit code will be printed to your backend server console.
            </div>

            <button
              type="submit"
              disabled={loading}
              style={{
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'center',
                gap: '8px',
                backgroundColor: 'var(--accent)',
                color: '#fff',
                padding: '12px',
                fontSize: '14px',
                fontWeight: '600',
                marginTop: '6px',
                opacity: loading ? 0.7 : 1
              }}
            >
              {loading ? 'Requesting Code...' : 'Send Verification Code'}
              <ArrowRight size={16} />
            </button>

            <button
              type="button"
              onClick={() => handleModeChange('login')}
              style={{
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'center',
                backgroundColor: 'transparent',
                border: '1px solid var(--border-color)',
                color: 'var(--text-secondary)',
                padding: '10px',
                fontSize: '13px',
                fontWeight: '500'
              }}
            >
              Cancel & Back to Sign In
            </button>
          </form>
        )}

        {/* ── MODE: FORGOT PASSWORD (STEP 2: ENTER CODE & RESET) ── */}
        {mode === 'forgot' && forgotStep === 2 && (
          <form onSubmit={handleResetPassword} style={{ display: 'flex', flexDirection: 'column', gap: '16px' }}>
            <div>
              <label style={{ display: 'block', fontSize: '13px', fontWeight: '500', marginBottom: '6px', color: 'var(--text-secondary)' }}>
                Account Email
              </label>
              <div style={{ position: 'relative' }}>
                <Mail size={18} style={{ position: 'absolute', left: '12px', top: '12px', color: 'var(--text-muted)' }} />
                <input
                  type="email"
                  required
                  value={email}
                  onChange={(e) => setEmail(e.target.value)}
                  style={{ width: '100%', padding: '10px 14px 10px 38px', fontSize: '14px' }}
                />
              </div>
            </div>

            <div>
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: '6px' }}>
                <label style={{ display: 'block', fontSize: '13px', fontWeight: '500', color: 'var(--text-secondary)' }}>
                  6-Digit Verification Code
                </label>
                <span
                  onClick={() => { setForgotStep(1); resetAllFields(); }}
                  style={{ fontSize: '12px', color: 'var(--accent)', cursor: 'pointer', fontWeight: '500' }}
                >
                  Resend Code
                </span>
              </div>
              <div style={{ position: 'relative' }}>
                <ShieldCheck size={18} style={{ position: 'absolute', left: '12px', top: '12px', color: 'var(--accent)' }} />
                <input
                  type="text"
                  required
                  maxLength={10}
                  placeholder="e.g. 123456"
                  value={verificationCode}
                  onChange={(e) => setVerificationCode(e.target.value)}
                  style={{ width: '100%', padding: '10px 14px 10px 38px', fontSize: '14px', letterSpacing: '0.1em', fontWeight: '600' }}
                />
              </div>
              <p style={{ fontSize: '11px', color: 'var(--text-muted)', marginTop: '4px' }}>
                Check the backend terminal log for <code style={{ color: 'var(--warning)' }}>[DEV AUTH] Verification code</code>.
              </p>
            </div>

            <div>
              <label style={{ display: 'block', fontSize: '13px', fontWeight: '500', marginBottom: '6px', color: 'var(--text-secondary)' }}>
                New Password
              </label>
              <div style={{ position: 'relative' }}>
                <Lock size={18} style={{ position: 'absolute', left: '12px', top: '12px', color: 'var(--text-muted)' }} />
                <input
                  type="password"
                  required
                  placeholder="•••••••• (min 8 characters)"
                  value={password}
                  onChange={(e) => setPassword(e.target.value)}
                  style={{ width: '100%', padding: '10px 14px 10px 38px', fontSize: '14px' }}
                />
              </div>
            </div>

            <div>
              <label style={{ display: 'block', fontSize: '13px', fontWeight: '500', marginBottom: '6px', color: 'var(--text-secondary)' }}>
                Confirm New Password
              </label>
              <div style={{ position: 'relative' }}>
                <Lock size={18} style={{ position: 'absolute', left: '12px', top: '12px', color: 'var(--text-muted)' }} />
                <input
                  type="password"
                  required
                  placeholder="••••••••"
                  value={confirmPassword}
                  onChange={(e) => setConfirmPassword(e.target.value)}
                  style={{ width: '100%', padding: '10px 14px 10px 38px', fontSize: '14px' }}
                />
              </div>
            </div>

            <button
              type="submit"
              disabled={loading}
              style={{
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'center',
                gap: '8px',
                backgroundColor: 'var(--accent)',
                color: '#fff',
                padding: '12px',
                fontSize: '14px',
                fontWeight: '600',
                marginTop: '6px',
                opacity: loading ? 0.7 : 1
              }}
            >
              {loading ? 'Resetting Password...' : 'Reset Password'}
              <ArrowRight size={16} />
            </button>

            <button
              type="button"
              onClick={() => handleModeChange('login')}
              style={{
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'center',
                backgroundColor: 'transparent',
                border: '1px solid var(--border-color)',
                color: 'var(--text-secondary)',
                padding: '10px',
                fontSize: '13px',
                fontWeight: '500'
              }}
            >
              Back to Sign In
            </button>
          </form>
        )}

        {/* ── MODES: LOGIN & REGISTER ── */}
        {(mode === 'login' || mode === 'register') && (
          <form onSubmit={handleAuthSubmit} style={{ display: 'flex', flexDirection: 'column', gap: '16px' }}>
            {mode === 'register' && (
              <div>
                <label style={{ display: 'block', fontSize: '13px', fontWeight: '500', marginBottom: '6px', color: 'var(--text-secondary)' }}>
                  Full Name
                </label>
                <div style={{ position: 'relative' }}>
                  <User size={18} style={{ position: 'absolute', left: '12px', top: '12px', color: 'var(--text-muted)' }} />
                  <input
                    type="text"
                    required
                    placeholder="John Doe"
                    value={name}
                    onChange={(e) => setName(e.target.value)}
                    style={{ width: '100%', padding: '10px 14px 10px 38px', fontSize: '14px' }}
                  />
                </div>
              </div>
            )}

            <div>
              <label style={{ display: 'block', fontSize: '13px', fontWeight: '500', marginBottom: '6px', color: 'var(--text-secondary)' }}>
                Email Address
              </label>
              <div style={{ position: 'relative' }}>
                <Mail size={18} style={{ position: 'absolute', left: '12px', top: '12px', color: 'var(--text-muted)' }} />
                <input
                  type="email"
                  required
                  placeholder="name@example.com"
                  value={email}
                  onChange={(e) => setEmail(e.target.value)}
                  style={{ width: '100%', padding: '10px 14px 10px 38px', fontSize: '14px' }}
                />
              </div>
            </div>

            {mode === 'login' && (
              <div>
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: '6px' }}>
                  <label style={{ display: 'block', fontSize: '13px', fontWeight: '500', color: 'var(--text-secondary)' }}>
                    Password
                  </label>
                  <span
                    onClick={() => handleModeChange('forgot')}
                    style={{ fontSize: '12px', color: 'var(--accent)', cursor: 'pointer', fontWeight: '500' }}
                  >
                    Forgot Password?
                  </span>
                </div>
                <div style={{ position: 'relative' }}>
                  <Lock size={18} style={{ position: 'absolute', left: '12px', top: '12px', color: 'var(--text-muted)' }} />
                  <input
                    type="password"
                    required
                    placeholder="••••••••"
                    value={password}
                    onChange={(e) => setPassword(e.target.value)}
                    style={{ width: '100%', padding: '10px 14px 10px 38px', fontSize: '14px' }}
                  />
                </div>
              </div>
            )}

            {mode === 'register' && (
              <div>
                <label style={{ display: 'block', fontSize: '13px', fontWeight: '500', marginBottom: '6px', color: 'var(--text-secondary)' }}>
                  Password
                </label>
                <div style={{ position: 'relative' }}>
                  <Lock size={18} style={{ position: 'absolute', left: '12px', top: '12px', color: 'var(--text-muted)' }} />
                  <input
                    type="password"
                    required
                    placeholder="•••••••• (min 8 characters)"
                    value={password}
                    onChange={(e) => setPassword(e.target.value)}
                    style={{ width: '100%', padding: '10px 14px 10px 38px', fontSize: '14px' }}
                  />
                </div>
              </div>
            )}

            <button
              type="submit"
              disabled={loading}
              style={{
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'center',
                gap: '8px',
                backgroundColor: 'var(--accent)',
                color: '#fff',
                padding: '12px',
                fontSize: '14px',
                fontWeight: '600',
                marginTop: '10px',
                opacity: loading ? 0.7 : 1
              }}
            >
              {loading
                ? 'Authenticating...'
                : (mode === 'register' ? 'Create Account' : 'Sign In')}
              <ArrowRight size={16} />
            </button>
          </form>
        )}

        <div style={{ textAlign: 'center', marginTop: '24px', fontSize: '13px', color: 'var(--text-secondary)' }}>
          {mode === 'register' && (
            <>
              Already have an account?{' '}
              <span
                onClick={() => handleModeChange('login')}
                style={{ color: 'var(--accent)', cursor: 'pointer', fontWeight: '600' }}
              >
                Sign In
              </span>
            </>
          )}
          {mode === 'login' && (
            <>
              Don't have an account yet?{' '}
              <span
                onClick={() => handleModeChange('register')}
                style={{ color: 'var(--accent)', cursor: 'pointer', fontWeight: '600' }}
              >
                Register
              </span>
            </>
          )}
          {mode === 'forgot' && (
            <>
              Remembered your password?{' '}
              <span
                onClick={() => handleModeChange('login')}
                style={{ color: 'var(--accent)', cursor: 'pointer', fontWeight: '600' }}
              >
                Sign In
              </span>
            </>
          )}
        </div>
      </div>
    </div>
  );
}

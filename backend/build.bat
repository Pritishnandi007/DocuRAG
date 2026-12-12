@echo off
set "JAVA_HOME=C:\Program Files\Java\jdk-21"
set "PATH=%PATH%;%USERPROFILE%\tools\maven\bin"
cd /d "C:\Users\Pritish Nandi\OneDrive\Desktop\pritish\rag-chatbot\backend"
mvn clean install

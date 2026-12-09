# Jarvis - Assistente de Voz Pessoal para Android / Echo Show 5

O **Jarvis** é um assistente de voz pessoal avançado desenvolvido em Kotlin e Jetpack Compose, otimizado para dispositivos IoT e Android (com foco especial na **Amazon Echo Show 5 Gen 2**, rodando LineageOS 18.1 / Android 11, arquitetura ARM32 `armeabi-v7a` e ~1GB de RAM).

---

## 🚀 Funcionalidades Principais

1. **Detecção Local de Wake Word ("Jarvis")**:
   - Utiliza **Sherpa-ONNX** otimizado para arquitetura ARM32 (`armeabi-v7a`), funcionando de forma local e eficiente em segundo plano.
2. **Conversação Bidirecional por Voz com Gemini Live**:
   - Integração com **Firebase AI Logic** (`Firebase.ai`) para streaming de áudio natural em português brasileiro (`pt-BR`).
3. **Arquitetura de Comandos Segura**:
   - Execução restrita e permitida de comandos locais (consulta de hora/data, estado da rede, alteração de configurações e navegação de telas), com validação rigorosa de parâmetros e prevenção contra controle irrestrito.
4. **Interface M3 Leve e Profissional**:
   - Painel de status em tempo real, indicador de escuta, controle de volume, sensibilidade e botão de conversa manual.
   - Design sem animações contínuas excessivas, otimizado para baixo consumo de bateria e CPU em repouso.

---

## 📦 Detalhes do APK Gerado

- **Caminho do APK no Projeto**: `app/build/outputs/apk/debug/app-debug.apk`
- **Tamanho**: ~116 MB (incluindo binários nativos ARM32 e ARM64/x86_64).
- **ABIs Suportadas**: `armeabi-v7a` (compatível com Echo Show 5), `arm64-v8a`, `x86_64`.
- **SDK Alvo**: Android 11 (API 30) até Android 14+ (API 36).

---

## 📥 Como Baixar e Instalar o APK

### Método 1: Via AI Studio (Painel de Configurações)
1. Abra o menu de configurações do projeto no **AI Studio**.
2. Selecione a opção para gerar / exportar o **APK de depuração (Debug APK)**.
3. Transfira o arquivo `app-debug.apk` para o dispositivo (via ADB sideload, cartão SD ou gerenciador de arquivos).

### Método 2: Instalação Manual (Ex: Amazon Echo Show 5 / Android)
1. Ative a **Instalação de aplicativos de fontes desconhecidas** nas configurações de segurança do dispositivo Android.
2. Transfira e execute o arquivo `app-debug.apk`.
3. Conceda as permissões necessárias (Microfone e Acesso à Rede) na primeira inicialização.

---

## 🐙 Publicação no GitHub

Para publicar este projeto e o APK gerado no seu repositório GitHub:

1. **Exportar o Código**:
   - Utilize a opção de exportação do AI Studio (ZIP) ou inicialize o git localmente:
     ```bash
     git init
     git add .
     git commit -m "feat: Jarvis Voice Assistant for Android ARM32 / Echo Show"
     ```
2. **Conectar ao Repositório Remoto**:
   ```bash
     git remote add origin https://github.com/SEU_USUARIO/jarvis-android.git
     git branch -M main
     git push -u origin main
   ```
3. **Publicar Release com o APK**:
   - No GitHub, acesse **Releases** > **Draft a new release**.
   - Anexe o arquivo `app/build/outputs/apk/debug/app-debug.apk` como binário da release.
   - Inclua as instruções de instalação acima.

---

## 📋 Requisitos de Sistema
- Android 11 (API 30) ou superior.
- Arquitetura `armeabi-v7a` (ARM32) ou `arm64-v8a`.
- Permissão de microfone ativa para detecção de voz.
- Conexão com a internet para as chamadas em tempo real do Gemini Live via Firebase AI Logic.

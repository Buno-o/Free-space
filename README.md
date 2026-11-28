# Free Space

App Android que limpa o cache de **todos** os apps com um botão, libera RAM e tem um
widget na tela inicial mostrando o cache total do celular.

Compatível do **Android 4.1 (API 16) ao Android 16**. Não usa AndroidX, só a API nativa do Android.

## Como gerar o APK

### Opção 1: GitHub Actions (automático)
A cada push na branch `main`, o workflow **Gerar APK e publicar versão** compila o app.
A versão é `1.0.<número do build>`. O APK aparece em **Releases** e também em **Actions → Artifacts**.

**Uma vez só, configure a chave de assinatura** em *Settings → Secrets and variables → Actions → New repository secret*:

| Nome | Valor |
|---|---|
| `KEYSTORE_BASE64` | conteúdo do arquivo `KEYSTORE_BASE64.txt` |
| `KEYSTORE_PASSWORD` | conteúdo do arquivo `password.txt` |

Sem esses segredos o APK ainda é gerado (em Artifacts), mas nenhuma versão é publicada.
Isso é proposital: cada build teria uma assinatura diferente e a atualização não instalaria por cima.

### Opção 2: Android Studio
Abra a pasta → espere o Gradle sincronizar → **Build → Build APK(s)**.
Ou no terminal: `./gradlew :app:assembleRelease`, e o APK sai em `app/build/outputs/apk/release/`.

## Como o app limpa o cache (escolhe sozinho o melhor modo)

| Aparelho | Modo | Precisa de |
|---|---|---|
| Com root (Magisk/KernelSU) | `pm trim-caches` + apaga as pastas de cache, tudo instantâneo | Ligar "Modo root" |
| Android 4.1 a 5.1 | Limpeza direta pelo sistema, sem root | Nada |
| Android 6 ao 16 sem root | Acessibilidade: abre cada app e toca em "Limpar cache" | Ativar a acessibilidade |

Desde o Android 6 o Google proíbe um app de apagar o cache de outro direto. Por isso,
sem root, o Free Space faz o que você faria na mão, só que sozinho e rápido. Ele **nunca**
toca em "Limpar dados" ou "Limpar armazenamento".

### Android 13+: "Configuração restrita"
Se o Free Space aparecer cinza na Acessibilidade (acontece com apps instalados por APK):
**Configurações → Apps → Free Space → ⋮ (canto superior) → Permitir configurações restritas**
e depois ative de novo.

## Limpar RAM
1. Encerra os processos em segundo plano de todos os apps.
2. Com root: `am kill-all` + `drop_caches`.
3. Com a acessibilidade ativa: abre os Recentes e toca em "Fechar tudo".

No Android 14+ o sistema só deixa fechar outros apps pelo passo 2 ou 3.

## Atualização automática
Uma vez por dia o app consulta `github.com/Buno-o/Free-space/releases/latest`.
Se tiver versão nova, ele mostra uma notificação e um aviso no topo do app; é só tocar para baixar o APK.
A checagem também roda ao abrir o app (no máximo uma vez a cada 24 h) e volta a ser agendada depois de reiniciar o celular.
Para checar na hora, use o botão **Verificar atualização** no fim da tela.

## Widget
Segure na tela inicial → Widgets → **Free Space**. Ele mostra:
- o cache total de todos os apps, que muda de cor: verde abaixo de 500 MB, amarelo até 2 GB e vermelho acima disso;
- a RAM livre;
- os botões **LIMPAR** e **⟳** (atualizar).

Ele se atualiza a cada 30 minutos, ao abrir o app e depois de cada limpeza.
No Android 8+ ele precisa da permissão **Acesso ao uso**, que o app pede.

## Compatibilidade da limpeza automática
- Rótulos de botão em PT, EN, ES, FR, DE e IT (Pixel/AOSP, Samsung One UI, Motorola, etc.).
- Xiaomi/HyperOS: a tela de "Limpar cache" é diferente. Prefira o modo root ou o limpador nativo da Xiaomi.

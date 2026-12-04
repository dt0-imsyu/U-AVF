# U-AVF 1.2.5

[Releases](https://github.com/dt0-imsyu/U-AVF/releases) · [Report a bug / Сообщить об ошибке](https://github.com/dt0-imsyu/U-AVF/issues)

[What's new in 1.2.5 / Что нового в 1.2.5](docs/release-preparation/RELEASE_1.2.5.md)

<img src="docs/screenshots/home.jpg" alt="U-AVF home screen with Ubuntu and Windows workspaces" width="100%">

*U-AVF — Home / Главный экран*

<details>
<summary><b>Русский</b></summary>

U-AVF запускает **Ubuntu Desktop** и **Windows 11 ARM64 (экспериментально)** на Android-планшете без root, используя Android Virtualization Framework (AVF).

U-AVF разрабатывается под чипы **MediaTek** и тестируется на **Samsung Galaxy Tab S11 (One UI 8.5/9)**. Он также может работать на других устройствах с **графикой Mali**, включая некоторые устройства на Google Tensor, но совместимость не гарантируется. Ubuntu и Windows можно установить одновременно.

### Первый запуск

1. Скачайте APK из раздела [Releases](https://github.com/dt0-imsyu/U-AVF/releases). Нужны **Android 16 или новее**, процессор ARM64 и поддержка пользовательских виртуальных машин AVF.
2. Включите **отладку по USB** и подключите планшет к компьютеру с [Android Platform Tools](https://developer.android.com/tools/releases/platform-tools). Выполните команды:

   ```sh
   adb devices
   adb shell pm grant com.example.winavf android.permission.MANAGE_VIRTUAL_MACHINE
   adb shell pm grant com.example.winavf android.permission.USE_CUSTOM_VIRTUAL_MACHINE
   ```

После первого запуска U-AVF **автоматически проверит совместимость** (основные разрешения, возможности запуска VM, CPU, рендеринг и другие функции).

Проверка проходит на самом устройстве. Отправка диагностического отчёта необязательна и возможна только с вашего согласия. Отчёты помогают расширять поддержку других устройств, поэтому мы будем благодарны за ваши тесты.

Подробнее — в [политике конфиденциальности](https://github.com/dt0-imsyu/U-AVF/blob/main/docs/release-preparation/PRIVACY.md).

<img src="docs/screenshots/compatibility-check.jpg" alt="Результаты проверки совместимости: разрешения, виртуализация, UEFI, гостевая система, графика, звук и ввод, управление VM" width="100%">

*Результаты проверки совместимости: разрешения, виртуализация, UEFI, гостевая система, графика, звук и ввод, управление VM*

### Ubuntu Desktop

1. Скачайте официальный [ISO Ubuntu 24.04.5 Desktop ARM64](https://cdimage.ubuntu.com/ubuntu/releases/24.04/release/).
2. Откройте в U-AVF **Системы → Создать воркспейс → Ubuntu**. Выберите ISO и размер диска.
3. Выберите профиль графики, пройдите установку Ubuntu и перезапустите виртуальную машину. После этого Ubuntu можно запускать из своего воркспейса.

<img src="docs/screenshots/ubuntu-workspace.jpg" alt="Воркспейс Ubuntu 24.04 с настройками ресурсов, экрана, ввода, звука, сети и дисков" width="100%">

*Воркспейс Ubuntu 24.04 и настройки виртуальной машины*

<img src="docs/screenshots/starting-ubuntu.jpg" alt="Запуск Ubuntu: загрузка UEFI" width="100%">

*Запуск Ubuntu: загрузка UEFI*

<img src="docs/screenshots/ubuntu-desktop.jpg" alt="Рабочий стол Ubuntu 24.04.5 GNOME в U-AVF с разрешением 1920x1200" width="100%">

Имеются два режима рендеринга:

- **LLVMPIPE** — основной, рекомендуемый вариант (20–30 FPS).
- **SOFTPIPE** — резервный режим графики с более низкой производительностью.

Если хотите сначала попробовать Ubuntu без установки, откройте **Системы → Временная Live-сессия**. Для неё отдельно настраиваются процессор и память.

### Windows 11 ARM64

**Порядок установки:**

1. Скачайте ISO Windows 11 ARM64 с [сайта Microsoft](https://www.microsoft.com/en-us/software-download/windows11arm64).
2. В U-AVF откройте **Системы → Создать воркспейс → Windows**, выберите ISO и нажмите **Автоматическая установка**.
3. Следуйте инструкциям на экране. После установки Windows можно будет запускать из её воркспейса.

Проверенные ISO: **Windows 11 ARM64 26H2 (английский)** и **25H2 (русский, сборка 26200.6584)**. Другие образы могут не поддерживать автоматическую установку.

<img src="docs/screenshots/windows-installer.png" alt="Автоматическая установка Windows: применение образа ARM64 через DISM в WinPE" width="100%">

*Автоматическая установка Windows: применение образа ARM64 через DISM в WinPE*

<img src="docs/screenshots/windows-desktop.jpg" alt="Рабочий стол Windows 11 ARM64 с открытыми параметрами системы" width="100%">

*Рабочий стол Windows 11 ARM64 с открытыми параметрами системы*

### Другие возможности

Поддерживаются сенсорный ввод, мышь и клавиатура, дополнительный перехват системных сочетаний клавиш (например, Command или Windows на внешней клавиатуре) и изменение конфигурации гостевой системы, где это возможно. Нужные логи можно искать, копировать и экспортировать.

Интерфейс доступен на русском, английском, испанском, немецком, упрощённом китайском и японском.

<img src="docs/screenshots/settings.jpg" alt="Настройки U-AVF: язык, тема, иконка приложения, проверка образа и приватность" width="100%">

### Известные проблемы

- **Windows пока работает с низкой частотой кадров (около 10–15 FPS).**

  Вывод изображения пока нестабилен: даже изменение масштаба в настройках Windows может привести к пропаданию картинки. Сейчас идёт работа над обновлением Windows-режима, которое должно повысить FPS и добавить звук, а также интернет.

### Сборка из исходников

Инструкция и зависимости находятся в [android-app/README.md](https://github.com/dt0-imsyu/U-AVF/blob/main/android-app/README.md). Для релизной сборки требуется совместимый базовый APK; обычной одной команды сборки Android-проекта недостаточно.

**Будьте аккуратны с собственными сборками.** Удаление U-AVF или очистка данных приложения могут удалить виртуальные диски. Рекомендуем устанавливать свои сборки как отдельное приложение с другим идентификатором пакета, а не поверх релизной версии.

[Лицензии](LICENSE) · [Подробности лицензирования](LICENSE_SCOPE.md) · [Сторонние компоненты](docs/release-preparation/THIRD_PARTY_COMPLIANCE.md) · [Сообщить об ошибке](https://github.com/dt0-imsyu/U-AVF/issues)

</details>

<details open>
<summary><b>English</b></summary>

U-AVF runs **Ubuntu Desktop** and **Windows 11 ARM64 (experimental)** on Android tablets without root, using the Android Virtualization Framework (AVF).

U-AVF is developed for **MediaTek chipsets** and tested on the **Samsung Galaxy Tab S11 (One UI 8.5/9)**. It may also work on other devices with **Mali graphics**, including some Google Tensor devices, but compatibility is not guaranteed. Both Ubuntu and Windows can be installed on the same device.

### Getting started

1. Download the APK from [Releases](https://github.com/dt0-imsyu/U-AVF/releases). You need **Android 16 or later**, an ARM64 processor, and support for custom AVF virtual machines.
2. Enable **USB debugging** and connect your tablet to a computer with [Android Platform Tools](https://developer.android.com/tools/releases/platform-tools). Run:

   ```sh
   adb devices
   adb shell pm grant com.example.winavf android.permission.MANAGE_VIRTUAL_MACHINE
   adb shell pm grant com.example.winavf android.permission.USE_CUSTOM_VIRTUAL_MACHINE
   ```

On first launch, U-AVF **automatically checks compatibility** (required permissions, VM launch capabilities, CPU, rendering, and other features).

The check runs on your device. Sending a diagnostic report is optional and requires your consent. Reports help us expand support to other devices, so we'd appreciate your test results.

See the [privacy policy](https://github.com/dt0-imsyu/U-AVF/blob/main/docs/release-preparation/PRIVACY.md) for details.

<img src="docs/screenshots/compatibility-check.jpg" alt="Compatibility check results: permissions, virtualization, UEFI, guest system, graphics, audio and input, and VM controls" width="100%">

*Compatibility check results: permissions, virtualization, UEFI, guest system, graphics, audio and input, and VM controls*

### Ubuntu Desktop

1. Download the official [Ubuntu 24.04.5 Desktop ARM64 ISO](https://cdimage.ubuntu.com/ubuntu/releases/24.04/release/).
2. In U-AVF, go to **Systems → Create workspace → Ubuntu**. Select the ISO and choose a disk size.
3. Choose a graphics profile, install Ubuntu, and restart the virtual machine. You can then launch Ubuntu from its workspace.

<img src="docs/screenshots/ubuntu-workspace.jpg" alt="Ubuntu 24.04 workspace with resource, display, input, audio, network and disk settings" width="100%">

*Ubuntu 24.04 workspace and virtual machine settings*

<img src="docs/screenshots/starting-ubuntu.jpg" alt="Starting Ubuntu: UEFI startup" width="100%">

*Starting Ubuntu: UEFI startup*

<img src="docs/screenshots/ubuntu-desktop.jpg" alt="Ubuntu 24.04.5 GNOME desktop running in U-AVF at 1920x1200" width="100%">

Two rendering modes are available:

- **LLVMPIPE** — the recommended default (20–30 FPS).
- **SOFTPIPE** — a fallback graphics mode with lower performance.

To try Ubuntu without installing it, go to **Systems → Temporary live session**. CPU and memory can be configured separately for the live session.

### Windows 11 ARM64

**Installation:**

1. Download a Windows 11 ARM64 ISO from [Microsoft](https://www.microsoft.com/en-us/software-download/windows11arm64).
2. In U-AVF, go to **Systems → Create workspace → Windows**, select the ISO, and choose **Automatic installation**.
3. Follow the on-screen instructions. Once installed, you can launch Windows from its workspace.

Tested ISOs: **Windows 11 ARM64 26H2 (English)** and **25H2 (Russian, build 26200.6584)**. Automatic installation may not work with other images.

<img src="docs/screenshots/windows-installer.png" alt="Automatic Windows installation: applying the ARM64 image with DISM in WinPE" width="100%">

*Automatic Windows installation: applying the ARM64 image with DISM in WinPE*

<img src="docs/screenshots/windows-desktop.jpg" alt="Windows 11 ARM64 desktop with the Settings app open" width="100%">

*Windows 11 ARM64 desktop with the Settings app open*

### Other features

U-AVF supports touch, mouse and keyboard input, optional capture of system keyboard shortcuts (such as the Command or Windows key on an external keyboard), and guest configuration options where available. Logs can be searched, copied and exported.

The interface is available in Russian, English, Spanish, German, Simplified Chinese and Japanese.

<img src="docs/screenshots/settings.jpg" alt="U-AVF settings: language, theme, app icon, image verification and privacy" width="100%">

### Known issues

- **Windows currently runs at a low frame rate (around 10–15 FPS).**

  Display output is still unstable: even changing the display scaling in Windows can cause the picture to disappear. An update to improve FPS and add audio and internet access is currently in development.

### Building from source

See [android-app/README.md](https://github.com/dt0-imsyu/U-AVF/blob/main/android-app/README.md) for build instructions and requirements. Release builds require a compatible base APK; this is not a standard one-command Android build.

**Be careful with custom builds.** Uninstalling U-AVF or clearing its app data may delete your virtual disks. We recommend installing custom builds as a separate app, with a different application ID, instead of updating the release version in place.

[Licenses](LICENSE) · [License scope](LICENSE_SCOPE.md) · [Third-party components](docs/release-preparation/THIRD_PARTY_COMPLIANCE.md) · [Report a bug](https://github.com/dt0-imsyu/U-AVF/issues)

</details>

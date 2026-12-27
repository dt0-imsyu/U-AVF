# OpenAVF (`staging`)

![Platform](https://img.shields.io/badge/Android-16%2B%20(AVF)-141414?style=flat-square)
![Arch](https://img.shields.io/badge/Arch-ARM64-141414?style=flat-square)
![Branch](https://img.shields.io/badge/Branch-staging-2b6cb0?style=flat-square)
![License](https://img.shields.io/badge/License-Source--Available%20%2B%20OSS-141414?style=flat-square)

> [!NOTE]
> Active development branch for **OpenAVF** (formerly U-AVF). Stable builds are published on [`main`](https://github.com/dt0-imsyu/U-AVF/tree/main) and in [Releases](https://github.com/dt0-imsyu/U-AVF/releases).

[Issues](https://github.com/dt0-imsyu/U-AVF/issues) · [License](LICENSE) · [Third-Party Notices](THIRD_PARTY_NOTICES.md)

<img src="docs/screenshots/home.png" alt="OpenAVF home screen" width="100%">

<details open>
<summary><b>English</b></summary>

OpenAVF runs **Windows 11 ARM64** and **Ubuntu Desktop ARM64** on Android devices without root, using the built-in Android Virtualization Framework (AVF).

Development and testing are focused on the **Samsung Galaxy Tab S11** (MediaTek MT6991 / Immortalis-G925, Android 16–17). Other Android 16+ devices with custom AVF support and Mali GPUs may also work, though behavior on untested hardware can vary.

### Features

- **Windows 11 ARM64 with GPU acceleration**: Direct3D 11 acceleration for ARM64, x64, and x86 apps over MaliBridge (Direct AHB), up to 1920×1200 at 120 Hz, with hardware-accelerated desktop and browser rendering.
- **Full multi-core CPU support**: 8-core SMP across Windows builds, single-socket ACPI topology with shared L3 cache and big.LITTLE core classes, plus `uclamp` and hugepages support.
- **Desktop input and system integration**: keyboard (including `Ctrl+Alt+Del`, `Win+L`, and UAC prompts), 1:1 mouse and touch input, two-way clipboard, audio, Wi-Fi/VPN networking, battery reporting, clock and timezone sync, and a shared Android ↔ Windows folder (`Z:\`).
- **Ubuntu Desktop ARM64**: full GNOME desktop or temporary live sessions without creating a disk image.

<img src="docs/screenshots/windows-desktop.png" alt="Windows 11 ARM64 desktop running in OpenAVF" width="100%">

### Requirements and setup

1. An **ARM64 device running Android 16 or newer** with custom AVF VM support.
2. Install the APK, enable USB debugging, and grant the two AVF permissions once via ADB:

   ```sh
   adb devices
   adb shell pm grant com.example.winavf android.permission.MANAGE_VIRTUAL_MACHINE
   adb shell pm grant com.example.winavf android.permission.USE_CUSTOM_VIRTUAL_MACHINE
   ```

3. Launch the app and let the built-in compatibility check complete (27 checks covering permissions, AVF, UEFI, guest boot, graphics, audio, and input).

<img src="docs/screenshots/diagnostics.png" alt="OpenAVF compatibility check passing 27 of 27 checks" width="100%">

### VM and app settings

Each virtual machine has its own disk image, memory limit (`4 / 5 / 6 GB` for Windows), refresh rate (`60 / 120 Hz`), and ISO path. On 12 GB devices, **5 GB** is the most reliable everyday setting; 6 GB works for heavier tasks but leaves less free memory for Android.

<img src="docs/screenshots/vm-settings.png" alt="Windows VM settings" width="100%">

App settings include interface language (English, Russian, Spanish, German, Simplified Chinese, Japanese), themes, launcher icon selection, image verification, and diagnostics export.

<img src="docs/screenshots/app-settings.png" alt="OpenAVF app settings" width="100%">

### Installing Windows or Ubuntu

- **Windows 11 ARM64**: download an official ARM64 ISO from [Microsoft](https://www.microsoft.com/en-us/software-download/windows11arm64), open **+ New Workspace → Windows**, select the ISO, and start automatic installation.
- **Ubuntu Desktop ARM64**: download [Ubuntu 24.04 Desktop ARM64](https://cdimage.ubuntu.com/ubuntu/releases/24.04/release/), create a new VM, or start a **Temporary Live Session**.

> [!WARNING]
> **Do not uninstall OpenAVF or clear app data when updating.** Android removes app storage together with your virtual disks. Always update in place (`adb install -r`).

### Building from source

Build instructions are in [`android-app/README.md`](android-app/README.md).

### License

Original OpenAVF code is licensed under [`LICENSE`](LICENSE) (see [`LICENSE-UAVF.txt`](LICENSE-UAVF.txt) and [`LICENSE_SCOPE.md`](LICENSE_SCOPE.md); earlier modules remain under [`LICENSE-APACHE-2.0.txt`](LICENSE-APACHE-2.0.txt)). Third-party open-source components keep their respective licenses — see [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).

</details>

<details>
<summary><b>Русский</b></summary>

OpenAVF запускает **Windows 11 ARM64** и **Ubuntu Desktop ARM64** на Android без root-прав через встроенный Android Virtualization Framework (AVF).

Основное тестовое устройство — **Samsung Galaxy Tab S11** (MediaTek MT6991 / Immortalis-G925, Android 16–17). На других устройствах с Android 16+, поддержкой пользовательских ВМ в AVF и графикой Mali приложение также может работать, но стабильность на непроверенных чипах не гарантируется.

### Возможности

- **Windows 11 ARM64 с аппаратным ускорением графики**: поддержка Direct3D 11 для ARM64-, x64- и x86-приложений через MaliBridge (Direct AHB), вывод до 1920×1200 при 120 Гц, аппаратное ускорение рабочего стола и браузера.
- **Полноценная работа всех ядер процессора**: 8-ядерный режим без привязки к конкретной сборке Windows, корректная топология одного процессора с общим L3-кэшем и распределением big.LITTLE, поддержка `uclamp` и hugepages.
- **Периферия и интеграция с Android**: полноценная клавиатура (включая `Ctrl+Alt+Del`, `Win+L` и окна UAC), точный ввод мыши и касаний 1:1, общий буфер обмена, звук, сеть Wi-Fi/VPN, отображение заряда батареи, синхронизация времени и общая папка Android ↔ Windows (`Z:\`).
- **Ubuntu Desktop ARM64**: полноценный рабочий стол GNOME или временный Live-режим без создания виртуального диска.

<img src="docs/screenshots/windows-desktop.png" alt="Рабочий стол Windows 11 ARM64 в OpenAVF" width="100%">

### Требования и первый запуск

1. Устройство **ARM64 с Android 16 или выше** и поддержкой пользовательских ВМ в AVF.
2. Установите APK, включите отладку по USB и один раз выдайте два разрешения через ADB:

   ```sh
   adb devices
   adb shell pm grant com.example.winavf android.permission.MANAGE_VIRTUAL_MACHINE
   adb shell pm grant com.example.winavf android.permission.USE_CUSTOM_VIRTUAL_MACHINE
   ```

3. Откройте приложение и дождитесь завершения встроенной проверки совместимости (27 тестов: разрешения, AVF, UEFI, запуск гостевой ОС, графика, звук и ввод).

<img src="docs/screenshots/diagnostics.png" alt="Проверка совместимости OpenAVF: пройдено 27 из 27 тестов" width="100%">

### Настройки виртуальных машин и приложения

Для каждой системы отдельно настраиваются объём памяти (`4 / 5 / 6 ГБ` для Windows), частота обновления (`60 / 120 Гц`), виртуальный диск и образ ISO. На устройствах с 12 ГБ ОЗУ самым стабильным вариантом на каждый день остаётся **5 ГБ**; 6 ГБ подходят для тяжёлых задач, но оставляют меньше свободной памяти для Android.

<img src="docs/screenshots/vm-settings.png" alt="Настройки виртуальной машины Windows" width="100%">

В настройках приложения доступны выбор языка (русский, английский, испанский, немецкий, китайский, японский), темы оформления, иконка приложения, проверка образов и экспорт диагностики.

<img src="docs/screenshots/app-settings.png" alt="Настройки приложения OpenAVF" width="100%">

### Установка Windows и Ubuntu

- **Windows 11 ARM64**: скачайте официальный образ ARM64 ISO с [сайта Microsoft](https://www.microsoft.com/en-us/software-download/windows11arm64), выберите создание новой системы Windows, укажите образ и запустите автоматическую установку.
- **Ubuntu Desktop ARM64**: скачайте [Ubuntu 24.04 Desktop ARM64](https://cdimage.ubuntu.com/ubuntu/releases/24.04/release/), создайте виртуальную машину или запустите **Временную Live-сессию**.

> [!WARNING]
> **Не удаляйте приложение и не очищайте его данные при обновлении.** Вместе с данными приложения Android удалит все виртуальные диски. Обновляйте только поверх текущей версии (`adb install -r`).

### Сборка и лицензии

Инструкция по сборке находится в [`android-app/README.md`](android-app/README.md).

Оригинальный код OpenAVF распространяется по лицензии проекта в [`LICENSE`](LICENSE) ([`LICENSE-UAVF.txt`](LICENSE-UAVF.txt), [`LICENSE_SCOPE.md`](LICENSE_SCOPE.md); более ранние модули — [`LICENSE-APACHE-2.0.txt`](LICENSE-APACHE-2.0.txt)). Сторонние открытые компоненты сохраняют свои лицензии — подробности в [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).

</details>

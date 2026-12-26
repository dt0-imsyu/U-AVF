# OpenAVF (`staging`)

![Platform](https://img.shields.io/badge/Android-16%2B%20(AVF)-141414?style=flat-square)
![Arch](https://img.shields.io/badge/Arch-ARM64-141414?style=flat-square)
![Branch](https://img.shields.io/badge/Branch-staging-2b6cb0?style=flat-square)
![License](https://img.shields.io/badge/License-Source--Available%20%2B%20OSS-141414?style=flat-square)

> [!NOTE]
> This is the active `staging` development branch for **OpenAVF** (formerly U-AVF). Expect ongoing work between builds. For tagged releases, check [`main`](https://github.com/dt0-imsyu/U-AVF/tree/main) and [Releases](https://github.com/dt0-imsyu/U-AVF/releases).

[Releases](https://github.com/dt0-imsyu/U-AVF/releases) · [Issues](https://github.com/dt0-imsyu/U-AVF/issues) · [License](LICENSE) · [Third-Party Notices](THIRD_PARTY_NOTICES.md)

<img src="docs/screenshots/home.png" alt="OpenAVF home screen with Windows ARM64 workspace" width="100%">

<details open>
<summary><b>English</b></summary>

OpenAVF runs **Windows 11 ARM64** and **Ubuntu Desktop ARM64** on stock Android tablets without root, using the Android Virtualization Framework (AVF).

The primary test target is the **Samsung Galaxy Tab S11** (MediaTek MT6991 / Immortalis-G925, Android 16–17). Other Android 16+ devices with custom AVF support and Mali GPUs may work as well, though hardware differences still cause quirks on untested SoCs.

### What works on `staging`

- **Jetpack Compose UI**: dark/light themes (OLED Black, Graphite, Light), 3 adaptive launcher icons (Midnight, Light, Matrix), live FPS toggle, and workspace controls.
- **Windows 11 ARM64 with Direct AHB GPU acceleration**: 1920×1200 up to 120 Hz via MaliBridge (`uavfgpu` WDDM + Vulkan bridge), hardware-accelerated DWM, Edge, and D3D11 rendering (`d3d11_cube_bench` at ~110–127 FPS on Tab S11).
- **Kernel-independent 8-core SMP + ACPI topology**: dynamic KD bootstrap across Windows Update builds, `PPTT` single-socket layout (`1 Socket, 8 Cores`, shared hardware L3 cache), heterogeneous `MADT` `EfficiencyClass` mapping from FDT, `uclamp` boost, and hugepages support with safe fallback.
- **Native desktop peripherals**: kernel VHF HID keyboard (`Ctrl+Alt+Del`, `Win+L`, UAC/Admin windows, remappable `Win+Arrows`), unbuffered 1:1 mouse/touch input, two-way clipboard, audio, Wi-Fi/VPN networking, native battery status, host-to-guest clock/timezone sync, and a shared Android ↔ Windows folder (`Z:\`).
- **Ubuntu Desktop ARM64**: full GNOME desktop via MaliBridge or live sessions without touching the disk.

<img src="docs/screenshots/windows-desktop.png" alt="Windows 11 ARM64 desktop running inside OpenAVF with Direct AHB" width="100%">

### Requirements and first launch

1. **Android 16 or newer** on ARM64 with custom AVF VM support.
2. Install the APK, enable USB debugging, and grant the two AVF permissions once via ADB:

   ```sh
   adb devices
   adb shell pm grant com.example.winavf android.permission.MANAGE_VIRTUAL_MACHINE
   adb shell pm grant com.example.winavf android.permission.USE_CUSTOM_VIRTUAL_MACHINE
   ```

3. Open the app and let the built-in compatibility check finish (27 checks covering permissions, AVF, UEFI, guest boot, graphics, audio/input, and lifecycle).

<img src="docs/screenshots/diagnostics.png" alt="OpenAVF compatibility diagnostics passing 27 of 27 checks" width="100%">

### Workspaces and settings

Each workspace keeps its own virtual disk, RAM limit (`4 / 5 / 6 GB` for Windows), refresh rate (`60 / 120 Hz`), and ISO reference. On 12 GB tablets, **5 GB RAM** is the most stable daily profile; 6 GB works for heavy single workloads but leaves less headroom for Android's `lmkd`.

<img src="docs/screenshots/vm-settings.png" alt="Windows workspace settings: memory, refresh rate, and virtual disk" width="100%">

App settings cover language (English, Russian, Spanish, German, Simplified Chinese, Japanese), color theme, launcher icon, image verification, and diagnostics export.

<img src="docs/screenshots/app-settings.png" alt="OpenAVF app settings: language, color themes, and launcher icons" width="100%">

### Installing guest systems

- **Windows 11 ARM64**: download an official ARM64 ISO from [Microsoft](https://www.microsoft.com/en-us/software-download/windows11arm64), go to **+ New Workspace → Windows**, pick the ISO, and run automatic setup.
- **Ubuntu Desktop ARM64**: download [Ubuntu 24.04 Desktop ARM64](https://cdimage.ubuntu.com/ubuntu/releases/24.04/release/), create an Ubuntu workspace or boot a **Temporary Live Session**.

> [!WARNING]
> **Never uninstall OpenAVF or clear app data when updating.** Android deletes app-private storage along with your virtual disks. Always update in place (`adb install -r`).

### Building from source

Build prerequisites and steps live in [`android-app/README.md`](android-app/README.md). Release/QA APKs merge the Compose UI build with the native runtime payload rather than using a single stock Gradle task.

### Licensing

Original OpenAVF code is licensed under [`LICENSE`](LICENSE) (see [`LICENSE-UAVF.txt`](LICENSE-UAVF.txt) and [`LICENSE_SCOPE.md`](LICENSE_SCOPE.md), with earlier modules remaining under [`LICENSE-APACHE-2.0.txt`](LICENSE-APACHE-2.0.txt)). Bundled and linked open-source components keep their own licenses; see [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).

</details>

<details>
<summary><b>Русский</b></summary>

OpenAVF запускает **Windows 11 ARM64** и **Ubuntu Desktop ARM64** на обычных Android-планшетах без root через встроенный Android Virtualization Framework (AVF).

Основное тестовое устройство — **Samsung Galaxy Tab S11** (MediaTek MT6991 / Immortalis-G925, Android 16–17). На других устройствах с Android 16+, поддержкой кастомных ВМ AVF и графикой Mali приложение тоже может работать, но поведение на непроверенных чипах не гарантируется.

### Что работает в ветке `staging`

- **Интерфейс на Jetpack Compose**: тёмная/графитовая/светлая темы, 3 адаптивные иконки лаунчера (Миднайт, Светлая, Матрица), переключатель счётчика FPS на лету и обновлённый Пункт управления.
- **Windows 11 ARM64 с ускорением Direct AHB**: 1920×1200 до 120 Гц через MaliBridge (`uavfgpu` WDDM + Vulkan-мост), аппаратный DWM, Edge и D3D11 (`d3d11_cube_bench` ~110–127 FPS на Tab S11).
- **8 ядер без привязки к версии ядра Windows**: динамический KD-резолвер переживает обновления Windows, ACPI `PPTT` собирает ядра в 1 сокет с общим L3-кэшем, `MADT EfficiencyClass` размечает big.LITTLE из FDT, включены `uclamp` и `hugepages` с безопасным откатом.
- **Периферия как на обычном ПК**: ядерная VHF HID-клавиатура (`Ctrl+Alt+Del`, `Win+L`, UAC и окна администратора, альтернативный хоткей для `Win+Стрелки`), небуферизованный ввод мыши 1:1, двусторонний буфер обмена, звук, Wi-Fi/VPN, статус батареи, автосинхронизация часов и часового пояса, общая папка Android ↔ Windows (`Z:\`).
- **Ubuntu Desktop ARM64**: рабочий стол GNOME через MaliBridge и временные Live-сессии без записи на диск.

<img src="docs/screenshots/windows-desktop.png" alt="Рабочий стол Windows 11 ARM64 в OpenAVF через Direct AHB" width="100%">

### Требования и первый запуск

1. **Android 16 или новее** (ARM64) с поддержкой пользовательских ВМ в AVF.
2. Установите APK, включите отладку по USB и один раз выдайте два разрешения через ADB:

   ```sh
   adb devices
   adb shell pm grant com.example.winavf android.permission.MANAGE_VIRTUAL_MACHINE
   adb shell pm grant com.example.winavf android.permission.USE_CUSTOM_VIRTUAL_MACHINE
   ```

3. При первом запуске приложение само прогонит 27 проверок совместимости (разрешения, AVF, UEFI, гостевая ОС, графика, звук, ввод, жизненный цикл).

<img src="docs/screenshots/diagnostics.png" alt="Диагностика совместимости OpenAVF: 27 из 27 проверок пройдены" width="100%">

### Воркспейсы и настройки

Для каждого воркспейса отдельно задаются память (`4 / 5 / 6 ГБ` для Windows), частота экрана (`60 / 120 Гц`), диск и образ ISO. На планшетах с 12 ГБ ОЗУ самым стабильным на каждый день остаётся профиль **5 ГБ**; 6 ГБ подходят для тяжёлых одиночных задач, но оставляют меньше запаса для Android `lmkd`.

<img src="docs/screenshots/vm-settings.png" alt="Настройки воркспейса Windows: память, частота экрана и виртуальный диск" width="100%">

В общих настройках доступны выбор языка (русский, английский, испанский, немецкий, китайский, японский), цветовая тема, иконка приложения, проверка образов и экспорт диагностики.

<img src="docs/screenshots/app-settings.png" alt="Настройки OpenAVF: язык, темы и иконки приложения" width="100%">

### Установка Windows и Ubuntu

- **Windows 11 ARM64**: скачайте официальный ARM64 ISO с [сайта Microsoft](https://www.microsoft.com/en-us/software-download/windows11arm64), откройте **+ Создать воркспейс → Windows**, укажите образ и запустите автоустановку.
- **Ubuntu Desktop ARM64**: скачайте [Ubuntu 24.04 Desktop ARM64](https://cdimage.ubuntu.com/ubuntu/releases/24.04/release/), создайте воркспейс или запустите **Временную Live-сессию**.

> [!WARNING]
> **Не удаляйте приложение и не очищайте его данные при обновлении.** Вместе с приватным хранилищем Android сотрёт все виртуальные диски. Обновляйте только поверх (`adb install -r`).

### Сборка и лицензии

Инструкция по сборке — в [`android-app/README.md`](android-app/README.md).
Оригинальный код OpenAVF распространяется по лицензии проекта в [`LICENSE`](LICENSE) ([`LICENSE-UAVF.txt`](LICENSE-UAVF.txt), [`LICENSE_SCOPE.md`](LICENSE_SCOPE.md), более ранние модули — [`LICENSE-APACHE-2.0.txt`](LICENSE-APACHE-2.0.txt)). Сторонние открытые компоненты и их лицензии перечислены в [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).

</details>

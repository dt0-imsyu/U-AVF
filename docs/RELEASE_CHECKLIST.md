# U-AVF release checklist

## U-AVF 1.2.5

- Record the final signed APK SHA-256 and shared EDK2 hash. Follow the [build guide](release-preparation/RELEASE_BUILD.md).
- Complete [device acceptance](release-preparation/ACCEPTANCE.md) and record the results in the [integration status](release-preparation/UAVF125-COMPATIBILITY-STATUS.md).
- Close the distribution items in [third-party compliance](release-preparation/THIRD_PARTY_COMPLIANCE.md) and include the [privacy notice](release-preparation/PRIVACY.md) in the final APK.
- Review the [release notes](release-preparation/RELEASE_1.2.5.md), README and screenshots. Obtain approval before publishing.

## Historical checklists

## Priority override — 2026-10-15

- Mavk native Android Vulkan core is now first R&D milestone, then Windows GPU,
  DroidDeck and Ubuntu Vulkan. Plan: ../../Mavk/docs/ROADMAP.md.
- Previous FPS follow-ups below are historical, not instructions to boot again.
  Keep actual56.2 source /56.1 callback result; physical60 and hardware Windows3D
  remain unproven. Test29 observation missed active source, not performance FAIL.
- VM[] confirmed; two helpers and ALL112 codec original readback PASS. No new
  APK, VM, firmware/platform changes, commit or publication for this handoff.

Updated: 2026-10-05

## Windows source gate — 2026-10-14

- Test28 fully cleaned cold: all5 original payload hashes and C9/50EF backups
  verified, ALL112 codec restored/readback, two baseline helpers restored, VM[].
  Follow-up29 SAME pipeline, continuous30s input plus SurfaceFlinger history
  collector (read-only), codec staged/readback; controller running exec7039,
  not another source/CPU/driver variant.60 physical sustained remains UNPROVEN.

- Real Desktop motion evidence NEW: primary Idd1920x1200, ordinary Explorer
  dragged33.06s. Interior30s source/encode56.233FPS; Android callbacks56.131FPS,
  pending<=1, receive-to-render6.942ms. Not synthetic/secondary drawable. Need
  continuous gesture + same-interval physical present fences before claiming60.
  CID2320 terminal600s no1DB; original two helpers restored; codec exact recovery
  still running exec25794. Guest native children0/0/topologyrestorePASS; validate
  cold5payload/trust cleanup next. Full product Windows goal remains incomplete.

- Current: one longer ordinary-workload test28 prepared/staged with four exact
  ESP backups/readbacks, same driver/encoder/platform.120s observation/180s
  device lifetime, actual native exit rejection tested again. Fifth temporary
  payload (device helper) included in exact C rollback. Codec112 blocks verified
  and CID2320 launched under UID10042, bounded600s observer. FPS still UNPROVEN;
  next fresh primary Desktop observation and20-30s ordinary-window motion.

- New guard guest integration PASS: currentC9CED/test original50EF backup exact,
  actual native DEVICE0/MOTION0 checked, primary1920x1200/60Hz apply + restoration
  readback PASS again (CID2319),600s live Desktop no1DB. Intermittent availability
  cause not proved; no selection/CPU changes. Driver/trust/payloads/helpers/ALL112
  codec restored.30s aperture too short for prepared real-window workload; next
  adequate controlled aperture rather than another static/missed FPS test.

- Latest: same-source retry no1DB in600s, but helper reported zero eligible
  monitor paths/EXIT8 (PnP problem0 != monitor/swapchain readiness). No active
  FPS test occurred. Original helpers/driver/trust/four payloads/ALL112 codec
  restored, VM stopped. Prepared native child exit guard tests PASS, prevents
  false parent EXIT0; read-only monitor identity/availability counters AA64
  helper7680B fits old slot,26 policy checks PASS. Neither new helper/script is
  guest staged yet. Next diagnose actual readiness, not random display flags.

- Active-motion follow-up NOT_RUN: unchanged8CPU path bugchecked1DB during
  Welcome before once26/driver admission. Initial native startup8/barrier0 PASS;
  later IPI wait~300s. No Idd failure/60FPS claim. Driver was not installed.
  Scoped cleanup PASS, all112 codec originals restored; exact crash FAT status
  bit preserved, no filesystem repair. Next bounded read-only runtime IPI state
  on already-occurring stop, baseline display/helpers, no CPU/graphics sweeps.

- Actual primary Default1920x1200/60Hz Idd topology + own pipe/x264/4052 PASS:
  native child EXIT0,88 encoded/sent frames27.75s (mostly static Desktop, NOT60).
  Both source handovers and exact topology restoration/readback verified in cold
  stream-generation logs; Android current report alone loses earlier generations.
  Driver/trust/files/helpers/codec ALL112 restored PASS. Keyboard Explorer and
  touch window drag execution observed. Next one active ordinary-window workload
  on the SAME source, preserve reports rather than change pipeline/platform.

- Current: actual Default Desktop and UIN1 Win+E/Explorer observed after USB-port
  change. Attempt24 child EXIT1 localized to pre-admission Motion readback, not
  Idd FPS: four interrupted candidate files, all original backups verified cold.
  Scoped recovery prepared/staged; actual recovery-block rejection/idempotence
  tests PASS. Fresh once25 uses unchanged platform/driver/encoder and captured
  child output. Primary Idd Desktop/60FPS still UNPROVEN; no production change.
  Older locked/not-deployed statements below are historical checkpoints.

- Offline same-worker server reconnect defect reproduced and fixed;4 host
  reconnect cycles/full pixels/pending-write teardown and existing IPC tests PASS.
  Matching signed AA64 driver/encoder/launcher built, not guest installed.
- Last isolated VM is stopped; both owned helpers and ALL112 temporary-codec
  blocks restored/readback PASS. Current-device codec gate rejects stale delivery
  reports; known-only metadata cleanup automatically audited, no generic repair.
- Actual user Desktop, primary-only Idd behavior/reconnect,input and60 presented
  FPS remain unverified. Do not repeat a locked NOT_RUN boot as a fresh experiment.

- Real Desktop gate NOT_RUN: last VM remained locked, once22 unconsumed;
  lock-screen fallback visibly works. Not another FPS result or driver failure.
- Offline source lifecycle fix compiled,22 policy tests/UVF1/I420 PASS; not guest
  deployed: before admission/after removal keep baseline, active primary Idd
  only→pipe, explicit broker reconnect on source transition.5s admission bound.
  Windows Desktop/source60/present60 and guest lifecycle checks remain pending.

- Latest: actual IddCx pipe→required x264→existing UVF1/4052/MediaCodec
  ~42.91 encodedFPS/25s, encode4.4–4.7ms,Android callbacks41–45/s,pending0.
  Winlogon/secondary-pattern context; real Desktop/physical presents/60 UNPROVEN.
  Driver/trust/files/helpers and exact temporary codec ALL112 blocks restored.
- Real Desktop helper built ARM64;26 pure-policy negative/geometry checks PASS.
  Temporary CCD topology only,no registry persistence; snapshot/restore/readback.
  Opt-in launcher requires unlocked Default console; no credential/security bypass.
  Lock screen keeps existing capture so waiting for Desktop cannot hide login UI.
  Guest real-Desktop validation pending; no product default changed.

- Opt-in IddCx→encoder local IPC publisher implemented and ARM64 DLL linked;
  actual host full-frame/backpressure/cancellation tests PASS twice.
  Guest SYSTEM/UMDF channel admission, receiver→x264 and Android-present FPS
  remain UNPROVEN. Unsigned candidate not installed; default source unchanged.
- Receiver PID/image/deadline/cancellation/full-pixel host tests PASS twice;
  finite ARM64 SYSTEM probe built, exact loaded driver SHA validation added.
  Own existing test key signs generated catalog; guest not staged/admitted.
- Guest delivery now verified; first pipe test stopped BEFORE admission on
  floating calendar/cert-validity check.3 own files and normal socket restored,
  no pipe/FPS PASS. Bounded UTC fixture with before/after log prepared for one
  retry; native timer/QPC/CPU/CI untouched. Clock root cause remains open.
- Guest pipe verified2026-10-14:43.184 source presentation numbers/s →42.504
  actual received packets/s over30s,19sequence gaps,1274sample changes.
  Not whole-image uniqueness/Android60. Exact UMDF identity/hash and SYSTEM
  receipt PASS. Scoped driver/trust/file/socket cleanup/readbacks PASS.
  Next receiver→existing x264/UVF1 opt-in integration and actual desktop proof.
- Idd receiver→existing C x264 encoder opt-in build/link implemented; owned
  BGRA→same I420/UVF1, 64000B fits existing encoder slot. Default no-IDD build
  and packet/conversion tests PASS. Actual pipe idle→resume test PASS.
  Guest encoded stream/Android-present/real desktop/input still unverified.
- Actual encoded stream on Android reached1025 receive/decode/render callbacks,
  ~34/s over30s, queue0/1. Confound: missing UAVF8.DLL caused OpenH264 fallback,
  so NOT x264 performance/physical-present/real desktop PASS. Fail-closed gate
  built. Exact native codec staging plan prepared read-only; typed apply/tests
  next. Driver/trust/3 own files/both encoder+socket rollback PASS.

- IddCx admission/secondary1200p buffers proven; latest GdiFlush source48.4984/s,
  waiting92.17%, copy0.713ms. Actual monitor60Hz; batching not bottleneck.
- Bounded D3D11 WARP flip-model source-only test completed:57.248 renderer
  Presents/s but44.4899 Idd presentations/s over30s,93.015% waiting,
  copy0.6866ms. No gain over GDI48.4984; source58 gate failed. Guest cleanup
  and cold socket rollback/readback PASS. Guest hardware3D remains absent;
  Android60 unproven. Do not integrate this as a production performance fix.
- Windows network/audio/clipboard/multi-workspace and full lifecycle parity
  remain open; existing Ubuntu production unaffected. No commit/push.

## 1.0.1 compatibility hotfix

- Signed APK version 1.0.1 / code15 installed in place; user acceptance confirmed.
- Actual packaged-platform hashes replace stale local-copy hash; device preflight all four checks PASS.
- OTA fingerprint invalidates old PASS; Skip test warns and does not bypass runtime checks; notice/button overlap removed.
- Four integrity tests, six Java suites, release signature/alignment and preservation of 43 runtime/native payloads PASS.
- SHA256 61729665D1FC185F6B327A3A4F04A24F56D71A1C260C0978109F7CB760CE7104.
- Scoped hotfix commit 4e466f6 pushed; GitHub v1.0.1 published as Latest, eight assets, APK digest matches local SHA256. Ubuntu data/runtime unchanged.
- Public hotfix details: docs/release-preparation/RELEASE_1.0.1.md. Unrelated Windows diagnostics excluded.

## Authoritative current release state (supersedes historical entries below)

### U-AVF1.0 / code14: PUBLISHED

- GitHub normal public release v1.0.0, Latest, not draft/prerelease, verified
  2026-10-04 12:35 Moscow. URL https://github.com/dt0-imsyu/U-AVF/releases/tag/v1.0.0
- Tag points to78656e7310285e9267fb5a443d8a3f367483fc33. APK395293350 bytes;
  GitHub asset SHA matches local4C0AAFC1...B4184D8. Eight public assets include
  signed APK/checksum, guide, privacy and scoped/preserved license documents.
- Final1.0 is published but NOT installed over the running tablet VM; tablet
  remains RC4. No VM data format or runtime rewrite performed during publication.

- Owner explicitly requested normal GitHub1.0 release with Firebase. Prior
  internal publication gates are not treated as product-store requirements.
  Source-compliance/key-recovery/global abuse limits remain unverified, NOT PASS.
- Signed1.0 APK SHA4C0AAFC1BAB2BF3000CBFDEB473C925FFA65DF15D151D390E26550D80B4184D8.
  Six Java suites, exact ESP, signature/alignment and43 payload identities PASS.
- Firebase real API acceptance PASS: valid create allowed; unauthenticated,
  read/update/delete, other-owner, consent=false, extra/oversized fields and
  run32 denied403. Two generated test identities cleaned, one marked report kept.
- Welcome has default-off cloud consent, purpose/data summary and Privacy details
  before consent. No invented expiry/deletion guarantees; working VM untouched.
- Curated source/license/UI/runtime commit pushed. Public1.0 tag will reference
  the final source commit; no keys/disks/internal/personal logs uploaded.

### Historical RC5 preparation

- Owner authorized publication2026-10-04; earlier no-publication instruction is
  superseded. Quick audit still found incomplete corresponding-source and
  Firebase policy/backend gates; no public release falsely declared ready.
- GitHub PRIVATE DRAFT v1.0.0-rc.5 created; APK and checksum uploaded. GitHub
  asset digest matches local7104BA12...B0295;395289254 bytes, uploaded state.
  No internal source checkpoints, keys, tokens, guest disks or personal logs uploaded.
  Draft target is historical HEAD18778a9; final source commit/tag alignment is
  required before publishing. This draft does not close publication gates.

- Signed RC5 SHA7104BA1221455B6F2E8098298E25C875C7D3F813FFAD7B3F07139EBEBD8B0295.
  Changes from tested RC4: explicit optional Firebase-cloud consent text and
  packaged privacy-purpose wording only;43 runtime payloads preserved.
- Owner chose Firebase cloud reporting for compatibility/development. No claim
  of local-only storage; opt-in remains off by default. Contact/retention/deletion
  and live backend verification unresolved, not invented or marked PASS.
- Current APK inventory refreshed:151 unique ELF hashes,145 not yet associated
  with exact preserved packages; five source-package archive checksum sets PASS.
  Full source/build/relink compliance still open. Inventory is not legal clearance.
- Portable encrypted signing-key backup script prepared and syntax checked;
  requires owner passphrase and independent recovery test, not executed.
- Production tablet remains tested RC4. RC5 not installed over the running VM.
- RC5 private kit frozen in F:/dt/UAVF-release-prep/2026-10-04-rc5. Signature,
  six Java suites, exact ESP/regression, ZIP/checksums/43 runtime identities and
  scoped-license checks PASS. No commit/publication; public HOLD remains.

### RC4 runtime acceptance baseline (unchanged in RC5)

- Ordinary signed RC4 built: 8C156D47A4BABCFF89C1B93AAE7B39A705904406BA199F5DA87E718B746D72F8.
- Clean isolated QA installation and repeat boot PASS: chosen qauser/password,
  real GDM login, normal GNOME session, Firefox Snap GUI and clipboard socket active.
- Valid encoded-stream EOF during GDM-to-user handoff now reconnects the same
  production backend (bounded three retries/minute). Repeat device login PASS;
  hardware c2.mtk.avc.decoder1920x1200 retained, pending0..1. No renewed FPS claim.
- Audio PCM follows the authenticated account; underruns0. Human listening and
  physical input/background lifecycle acceptance remain pending.
- Owner decision 2026-10-04: skip clipboard hot-toggle/bidirectional acceptance
  and real storage expansion/filesystem-growth tests for this release cycle.
  WAIVED, not PASS; untested behavior remains documented, no data resized/deleted.
- Installer security updates declined a metered connection; installation itself
  completed. Do not claim those updates were installed.
- RC3 is the rollback backup. Official ISO and production root were not formatted.
- RC4 ordinary APK installed in place on production package; code12 and both
  AVF permissions verified. Existing52GB workspace retained Installed ready.
  Private kit F:/dt/UAVF-release-prep/2026-10-04-rc4: checksums, release manifest,
  ZIP CRC, all43 payload identities and license-scope checks PASS.
- Ordinary production RC4 smoke PASS: existing installed GNOME visible,
  LVH1 revision2/capabilities7/agentStatus0 and hardware encoded1920x1200 output.
  No forced autologin migration of the old installed guest. VM left running.
- Public release still blocked on full acceptance, complete corresponding-source
  obligations, owner-approved privacy policy and portable signing-key recovery.

### RC4 preparation history (superseded by current candidate above)

- RC3 remains the known-good production backup. No production guest patch.
- Prepared account-policy fix: preserve installer GDM authentication settings;
  encoded display accepts explicit gdm greeter or normal user, audio discovers
  authenticated session and drops UID/GID rather than hardcoding uavf;
  clipboard rejects the greeter. No encoder/capture algorithm changes.
- Five session-policy unit tests + account-password guard + autoinstall audit
  + shell syntax PASS. Production installer source/payload exact audit PASS.
- Three copied prefixes rebuilt with exact allowed script deltas, early CPIO,
  kernel/launcher/GPT unchanged. Installer prefix E2555776EDE54AD8C9DC38B8E1225C6673931F07522167464691D4064484AA2D.
- RC4 QA/code12 built/signed, SHA454E15081E4E805108551A8623DCBD61E27FC7406D3C9840F674FC211F53AC32.
  Second clean QA install will erase ONLY disposable QA vda3; verify custom
  username + require-password greeter/login/audio/clipboard before promotion.
  Product gate NOT closed from static tests. No commit/publication.
- Second QA clean installation completed: custom qauser and Require password
  checked; protected vda1/vda3, account guard and all runtime late commands PASS.
  Security-update step declined metered connection; Setup DONE. Restart now
  requested; real greeter/login and custom-account agents await installed boot.
- RC4 device: real GDM greeter rendered, chosen password accepted and custom
  qauser GNOME session opened; audio PCM192KB/s follows authenticated session.
  Found GDM Xorg EOF incorrectly triggering raw fallback. Minimal APK-only
  session-handoff reconnect added (validated stream only, max3/minute);
  QA handoff APK SHA D13DFD78B2B570079E736DE87FF4E1B9094F43E791806A0A0BD32B3C0DCF0FC4.
  Repeat boot/login test PASS on SAME QA disk, no reinstall. Production root unchanged.
- Exact x264/GStreamer encoder ELF-to-package source association added;
  source archives checksum PASS. Source fetch manifest preserves prior records.

### Historical RC3 checkpoint (not the current RC4 candidate)

- Publication HOLD; no commit/push/tag. Historical private candidate RC3/code11:
  B0A7439CAF6A6DBA85C8D00982BD1EC78CACD53EE76B4C08A22EB3C4861B83C7.
- Production installed ESP recovery and installed GNOME boot verified; user root
  and official ISO preserved. Separate QA package owns disposable test disk.
- Clean QA installation: official ISO SAF import/hash, protected GPT/preflight,
  interactive credentials, curtin/account-safety guard and complete runtime
  late-command PASS. Restart now automatically reached installed GNOME;
  hardware1920x1200 display and PCM stream work (speaker test not repeated).
- Fixed RC2 readiness retry bug: revision1 answers had no pacing and exhausted
  attempt budget before firstboot completed. RC3 uses monotonic elapsed timeout,
  one-second preparing cadence and stale/stopped VM cancellation. Six Java
  regression suites PASS; unchanged43 runtime assets. Same QA disk shutdown,
  in-place APK update and repeat boot yield revision2/capabilities7/Installed ready.
- Completion requires normal installer Restart now, not unattended shutdown.
- Open product gate: forced uavf autologin must be reconciled with installer
  account/login choices. Do not claim those choices are fully supported yet.
- Remaining public gates: full device acceptance, corresponding-source/license
  compliance, privacy contact/retention/deletion and signing-key recovery.
- RC3 production APK installed in place; version/code and both AVF permissions
  verified. Original52GB installed GNOME launches with revision2/capabilities7,
  hardware1920x1200 display and PCM header. VM left running for user. Signature,
 16KiB alignment,43 runtime identities/checksums/ZIP/scope audit and6Java suites PASS.

### Current candidate hardening

- Removed the shared sample installer password. Interactive identity now starts
  locked; post-install readiness requires a real unlocked hashed-password user.
  Locked/missing/empty credentials rejected and selected-password fixture PASS.
- Rebuilt installer prefix changing exactly YAML + account-safety guard; early
  CPIO/kernel/launcher/GPT unchanged. Prefix 2B1DF0578426DD77068EBEB3ADAF64B4D8729CE58DED4A20F0F699F462837B4A.
- Telemetry reports actual package version, not a fixed development string.
  Added settings access to licenses/privacy/notices. Signed RC1 installed;
  permissions and in-app legal viewer verified on the tablet.
- Exact U-Boot/source and bundled GPL/LGPL inventory being checked. Privacy
  contact/retention/deletion pending owner confirmation; no public release.
- Existing installed Ubuntu/user disk remains intact. New identity template
  still requires a disposable clean-install acceptance test; not marked proven.
- Signed 1.0-rc.1/code9 prepared in F:/dt/UAVF-release-prep/2026-10-04-rc1;
  SHA C823122787A29866A2367360F91ADED75CB94F8FF0299A303E053828F0BDC842.
  Eight Java suites/43 payload identities/ZIP/manifest/legal assets/checksums PASS.
  Wrapper source rebuilt byte-identical; 38,550-file U-Boot source checkpoint.
  Publication HOLD: acceptance + full sources/privacy/key recovery. No commit.

### RC1 device acceptance: installed boot regression found

- Existing completed installation had an ESP handoff marker but no Android ready
  preference. Resume correctly detected it, then platform updater replaced ESP
  because it trusted only the preference. Serial proves boot=casper/Live, not
  installed GNOME. Do NOT count this launch as installed acceptance PASS.
- Root/ISO/GPT were not formatted. Prior ESP automatically backed up with SHA.
- RC2 fix in progress: preserve ESP when installed handoff exists or explicit
  installed resume is requested. Recovery accepts only the exact managed Live
  ESP and a unique hash-verified installed ESP backup; no root/ISO/GPT writes.
- Side-by-side com.example.winavf.releaseqa installed, permissions granted,
  official unchanged ISO copied. Clean QA install not started yet; never use
  the production user disk as a disposable fixture.
- Exact ELF association: TigerVNC 1.15.0+dfsg-2build1 and PulseAudio
  16.1+dfsg1-2ubuntu10.1. Corresponding DSC/source components downloaded from
  Ubuntu with SHA256 verification; complete dependency compliance still open.
- RC2/code10 signed and installed. Sparse recovery fixture PASS; tablet confirms
  INSTALLED_ESP_RECOVERY=RESTORED SHA256=E034AAA119F9F14F69969079DFDB365C4F4806B336D0F18DA6FC9A3AD5973A28.
  RC2 SHA B24C82EC41521E8CC2D4F51B0C97E2715F6612B37DAD4F34A88C346DC0AC4BC2.
- Recovery device acceptance PASS: installed uavf-ubuntu GNOME desktop restored,
  LVH1 revision2 LINUX_INSTALLED_RUNTIME_READY, keyboard Ctrl+Alt+T opens terminal,
  guest control connects, hardware H.264 Surface1920x1200 pending0. Static screen
  ~5updates/s is idle cadence, not an active-workload FPS benchmark. PCM stream
  advancing with underruns0; audible-output confirmation not repeated here.
  Normal guest shutdown reaches poweroff.target and crosvm exits. No root erase.
- Isolated clean QA install running: SAF import + official ISO hash,32GiB root,
  GPT/runtime/root-size preflight PASS. Installer auto-fullscreen and locked
  identity accepted; no password keeps Next disabled. Selected independent QA
  password; review shows vda1 boot/efi reused, vda3 root. Copy/late hook/first boot
  not yet counted PASS. Full evidence state: release-preparation/DEVICE_ACCEPTANCE_2026-10-04.md.

### 2026-10-04 verification audit

- APK SHA/ZIP/43 payloads/manifest/signature/alignment/ESP regression PASS.
  Packaged product runtime equals sources; full Java/shell/Python compile PASS.
  8Java suites +12Python unit tests PASS; installer/root size/clipboard guards PASS.
- Current tablet RC7 inspected read-only; installed bootstrap/socket present,
  hardware decoder pending0..1, audio stream advancing. No new FPS benchmark.
- Confirmed release items: sample fallback installer identity still present,
  fixed dev telemetry version, missing accessible in-APK legal notices. Privacy,
  GPL/LGPL source compliance, key recovery and RC8 device acceptance remain open.
  No change to working runtime or user data. Full audit: docs/release-preparation/
  RELEASE_AUDIT_2026-10-04.md. No commit/publication.

### 2026-10-04 release preparation / publication HOLD

- User reports remaining current functions work and requests preparation only,
  including new licensing. No commit/push/tag/release authorized or performed.
- Owner confirmed original non-borrowed code/design ownership. LICENSE is now
  an explicit index: legacy Apache preserved, scoped new original Android files
  use LICENSE-UAVF.txt with permission required for reuse. Original new changes
  in3 inherited Android files are scoped separately; old portions remain Apache.
  Headers + scope match; private baseline diff retained for provenance review.
  Native/guest/copyleft/artwork/unlisted files are not blanket-relicensed.
- Updated bilingual README/release notes/quick start, signing/migration facts,
  known bugs and honest RC8 tablet acceptance pending. No graphics/runtime changes.
- Private kit F:/dt/UAVF-release-prep/2026-10-04: RC8 APK, licensing/notes/notices,
  SHA256SUMS, private source checkpoint and baseline provenance diff. SHA checks,
  scoped headers/absence in inherited HEAD+origin tree, preserved Apache PASS.
  HEAD remains18778a9d88eab1f87cb279484bb1b0dbe28a057e; no commit/publication.
- Still blocking public distribution: exact third-party corresponding sources/
  build configs/relink obligations, provenance/legal review, privacy controller/
  retention/deletion, key recovery, RC8 smoke and accessible in-APK legal notices.

### 2026-10-04 clipboard after successful installation

- User confirms installation completed. Installed serial explicitly shows
  `Listening on uavf-clipboard.socket`: payload/socket staging is now proven;
  this is not another missing installer payload. End-to-end clipboard still pending.
- APK text sharing remains opt-in (default false). Previous toggle only applied
  on next VM start; cached clipboardVm also prevented connecting after hot enable.
  Fixed immediate enable/disable and connector reconciliation on the UI thread.
  Added truthful channel status in Diagnostics and content-free retry logging.
- Do not reinstall Ubuntu for this issue. Keep tested guest/display payloads
  unchanged. RC8 build, signature/alignment, all43 payload identities and clipboard
  wire tests PASS. Prepared private candidate, NOT installed while user VM active.
  SHA256 CDDB146E422B4F687C2A5D8344E787B015C68C84942D08D05889699073501429.
  Hot toggle + end-to-end clipboard acceptance on tablet still pending.

## Current priority: PRODUCT/UI phase (Figma74:10), no graphics R&D

### 2026-10-03 local release preparation (no publication)

- RC6 runtime proved ESP update + actual48GiB root size accepted; system copied,
  user created, installer reached late-command. Fatal CLIPBOARD_PAYLOAD_MISSING:
  initrd had UCIP files but init-bottom never copied them into durable Live root.
  Fixed hook stages all3 clipboard payloads, units and socket activation. Added
  early required runtime/license/frame source checks before partition formatting.
  Real extracted hook block tested against mock roots, all3 missing-file cases
  detected; shell syntax, static safety and32..1024GiB root sync regression PASS.
- New installer prefix changes only init-bottom hook + preflight; early CPIO,
  kernel, BOOTAA64, GPT, ISO and display implementations unchanged.
  Prefix79F0CF36D9584B5E11C9C844C6D9ACB037FA9E9D28B1C2C68FB849E9C0D70988;
  ESP704662E0AEEE62B0E9053E5E2BA35532AFF6B58960148FC61979BD7859B63658.
  RC7/code7 signature/alignment/payload SHA PASS; stopped failed Live session,
  installed in-place and opened app. Workspace/ISO not removed. Final APK
  positive/negative ESP regression PASS. Full installation acceptance still pending.
  Latest U-AVF 1.0.apk SHA256
  DB06F5C717EB4A74315066EA2B09022B0D8125126B7E7D52A4DF06E00B3B03AE.
- RC5 retry blocked BEFORE VM creation/writing ESP: generated ESP SHA incorrectly
  covered127MiB (rest-of-prefix), while updater correctly checks126MiB partition.
  Fix constant to FEFB53988E5D2A37FD170A96463A5F6F891881257454F90FBB490CF987C3A270;
  prefix bytes unchanged. Packaging helper corrected to bounded126MiB range.
  Release assembly now verifies actual packaged prefix+ESP hashes against Java
  constants and updater's explicit boundaries before building. Positive test PASS;
  intentionally incorrect127MiB SHA rejected PASS. Integrity protection retained.
  RC6/code6 build/signature PASS, installed in-place and opened. Final packaged
  APK prefix/ESP positive and negative regression PASS; all43 runtime payloads
  unchanged from audited root-size fix. Root-size runtime retry still pending.
  Latest private candidate U-AVF 1.0.apk SHA256
  4D02B634ABDB0D01E30287918723C660677811B8635B9EB12F90D3AF7A07615B.
- 48GiB install failure localized: Curtin preserved-vda3 verification expected
  fixed32GiB from template, actual48GiB. Fix: audited early-command reads vda3
  bytes and atomically changes ONLY uavf-root.size in /autoinstall.yaml before
  Subiquity reload. Existing GPT/ESP/ISO geometry/labels and root-only format
  protections unchanged. Regression32/48/64/96/128/256/1024GiB, idempotence,
  invalid size/geometry rejection PASS; shell syntax and static safety audit PASS.
- Installer prefix initrd diff exactly one file: uavf-install-preflight.sh.
  Early CPIO, kernel, BOOTAA64, GPT/pre-ESP unchanged; ISO not opened.
  New prefix4C20B323C50DE98D12A712EFD529742F7F9AFD606A2A18DDBF6028A754736F3C;
  ESP11B716A8D712BE1FB058E91C2D4D2E036E9221756EC80B0A1337D330CBE130A9.
  Previous prefix and failed48GiB logs backed up in F:\dt\UAVF-builds\install-size-fix-20261003.
  RC5/code5 build/signature PASS, failed Live VM stopped, update installed in-place.
  Disk not deleted/formatted; successful48GiB installer rerun not yet proven.
  Current private U-AVF 1.0.apk SHA256
  497CA33E8467AB86CCF21AD36043077B6A9E2ED2DA80B10F8C0CD0BFC9D08D53.
- Image-source button now opens Canonical's Ubuntu24.04.5 release page in an
  external browser instead of starting an APK download. UI explains Desktop
  ARM64 selection and Browse files import; SHA verification still runs on import.
  RC4/code4 build/signature PASS, installed in-place. No guest/runtime payload
  changes (43 payloads byte-identical). Browser launch not tapped in device UI.
  Current private candidate U-AVF 1.0.apk SHA256
  EBFCAC2949A9C070818A15CA913B7416E6834857EFB85E151D18D91D023A9E9D.
- Dashboard empty-state fix: no Ubuntu workspace card until persistent disk
  exists; shows No workspaces yet + primary Create workspace instead. A selected
  ISO alone is not a workspace. Workspace status badge enlarged for Setup required.
  RC3/code3 installed in-place; build/signature and unchanged43 payloads PASS.
  Latest candidate U-AVF 1.0.apk SHA256
  B50361BD5AB2F34A22F81646DFC1CB1DFF2BD3D296306EB2F567C0B6981C9817.
- RC2/code2 installed as an in-place release-signed update. Compatibility now
  checks ARM64, AVF API, both VM permissions and bundled platform integrity only.
  No ISO presence/hash or free-space queries in device compatibility; workspace
  creation/expansion capacity checks and ISO import integrity remain intact.
- Permission help lists both ADB grants, USB debugging/authorization instructions
  and actual permission states. Device regression PASS: temporarily revoked custom
  VM permission with no VM running, reached help, restored grant, tapped Check;
  returned to compatibility result PREREQUISITES_READY with explicit Continue,
  not dashboard/workspace. Both permissions restored. No VM launch performed.
- Latest private candidate: F:\dt\UAVF-release-prep\2026-10-03\candidate\U-AVF 1.0.apk,
  internal version0.1.0-rc.2/code2; SHA256
  F3A2EB609EBE98FBD5319E7CC9E5290B48BEAED40F9C4037C9FE9E58359729A7.
  Signature/alignment and all43 unchanged payloads verified; previous candidate
  backed up internally. Earlier RC1 archive is historical, not latest candidate.
- Owner requested preparation only; installer flicker, slow App Center and
  installed-status transition after first reboot intentionally not fixed.
- Kit:F:\dt\UAVF-release-prep\2026-10-03. Bilingual notes/usage, SHA256SUMS,
  privacy draft, upstream notices, private source checkpoint and license draft.
- Root LICENSE remains Apache2.0. Restrictive first-party draft NOT effective;
  existing Apache grants/third-party GPL/LGPL/BSD/OFL rights must be preserved.
- Release-mode candidate0.1.0-rc.1/code1, debuggable=false, backup disabled;
  external test intents disabled in release mode. All43 tested assets/native
  payloads byte-identical to installed development reference. Signature/alignment
  verified with separate RSA4096 certificate. APK SHA256:
  396D49B8916D3DC0824FB49CF1F9A4D30FC4F66AB717EF31109F737E510A300C.
- Private signing key outside repo/kit; DPAPI credential. Portable secure backup
  and debug-to-release workspace migration remain required. Do not uninstall the
  user's debug app to test a different signature. Candidate not installed.
- PUBLICATION=HOLD: scoped license approval, corresponding sources/compliance,
  privacy and clean-install/device acceptance. No commit/tag/push/release performed.
- User waived existing workspace data and requested release installation.
  Release APK installed2026-10-03 19:43 Moscow; package was already absent before
  installation. Welcome screen/startup PASS; public Documents/U-AVF ISO retained.
  Filename renamed U-AVF 1.0.apk; internal version remains0.1.0-rc.1/code1.
  Clean-install/runtime acceptance is still pending; startup smoke is not full acceptance.

### 2026-10-03 installation clipboard / selectable root storage

- Root cause: install bootstrap omitted the existing clipboard4054 agent/units;
  loose APK assets were not enough to provision a fresh installed system.
  Installer prefix now embeds all three payloads; late-command copies them and
  enables socket activation. Idempotency compares agent and unit contents, so an
  older runtime-v5 marker cannot skip this correction.
- Current guest evidence: GTK agent READY, UID1000 DISPLAY:0; Android4054 connected.
  Clipboard wire tests3/3 PASS. Fresh installation end-to-end remains to be tested;
  current-session repair is not counted as a fresh-install acceptance test.
- Root filesystem expanded online without formatting: df reports40GiB total.
  Growth service now keeps the root mount writable while protecting /usr and /etc.
  resize2fs output is captured, never written into the binary UCTL socket.
  Storage helper tests5/5 PASS; sandboxed automatic growth after next boot pending.
- New workspace storage chooser:32/48/64/96/128/256GiB, free-space check and actual
  partition creation use the selected value. Existing disk is never recreated.
  Storage label reads GPT rather than a fixed32GiB string. Geometry test covers
  32–1024GiB and rejects invalid sizes; installer preflight accepts variable root
  size while protecting the exact ESP/ISO layout.
- Exact initrd delta:4 replaced files (bootstrap, preflight, control agent/unit),
  3 clipboard additions. Early CPIO/kernel/launcher/pre-ESP unchanged; production
  display payload source audit PASS. Official ISO and user data untouched.
- Prefix SHA256:19DE490936727E5B5CBD530716704EEF443F0AF649B89201C5A919B77F338A3A.
  Candidate directory:F:\dt\UAVF-builds\clipboard-storage-20261003\apk-release.
  Do not reinstall/format the user's system merely to validate this change.
  Pending: fresh-install clipboard acceptance and new-size install acceptance.
  APK SHA256:5791F0930C53012DEB8B43E4D19391E16BF4082AA7F1EE3F9C81526B07EB878D.
  Installed2026-10-03 19:00 Moscow after user stopped VM, without clearing data.
  Launch smoke PASS: workspace Installed/ready, no startup fatal/font error.

### Latest product acceptance backlog

2026-10-03 Dialog pass: all in-app AlertDialog.Builder call sites migrated to
ProductDialog (install/reinstall/delete, storage choice/expansion, notices).
Shared Lexend font, dark cards, selected-choice accent, destructive-action style,
bounded scroll content and fixed action footer; subtle180ms slide, no flashing fade.
System SAF file pickers and Android permission screens intentionally remain OS-owned.
Storage/install/runtime behavior unchanged. No commit or publication.
APK SHA256:992E89EB9DA884649F837ECFF78F027E5A6D0A471BE354E0CD6DBB19DAB06F32.
Installed on tablet with VM stopped; no app-data reset. Compilation/signing,
51 preserved package entries and19 UI assets PASS. Reinstall confirmation
visually inspected and dismissed without executing installation/deletion.

- [ ] Clear OS selection and whole-card click targets; non-flashing transitions.
- [ ] Real capability values and animated running/completed/error diagnostics.
- [ ] Panel shortcut opens/closes via accessibility; mouse buttons and guest cursor.
- [ ] Background/rotation restores encoded display; dismissible fallback notice.
- [ ] Dark-only settings, language/global permissions and visible navigation.
- [ ] Separate Live settings and general ARM64 ISO preparation, not hash bypass.
- [ ] Safe installed-disk expansion with filesystem growth.
- [ ] Scoped shared-folder bridge using user-selected public Android directory.

First patch: OS selection, panel closing, explicit encoded pause/resume and dark-only
appearance. Right-edge hold/swipe-left replaces left-edge gesture. Java compilation,
signing, baseline32-entry integrity and lifecycle serial replay PASS. Candidate:
`F:\dt\UAVF-builds\product-ui-20261003\product-feedback-right-edge\WinAVF-test.apk`,
SHA256 `46E7629BA49CE389A148D848DDE60B001060F7C0C58A18B598E6793CFEDE094D`.
Not installed: VM active. Device acceptance remains pending; preserve user session.

Onboarding correction: read Figma294:10/41/80 and342:2 directly. Native welcome
and compatibility layouts added; removed welcome test bypass. Results come from
real ABI/AVF/permissions/storage/SHA checks, not design-state literals. Runtime
boot/vsock verified only after UCTL HELLO and successful SESSION_INFO; renderer
requires an actual VirGL/Mali renderer line, never merely a DRM device/feature.
Optional sharing defaults OFF. The Firebase client is now connected; only an
explicitly opted-in completed compatibility check submits bounded results.

2026-10-03 Setup-style pass: removed misleading "Review Ubuntu setup options"
dashboard action. A noninteractive support card states the single Ubuntu-workspace
limit and that Windows installation is unavailable. Shared original transparent
Setup ambient assets, Lexend font, dark bordered cards and green primary buttons
now style both native canvas pages and remaining product menus. Welcome consent
group is centered under Get started. Tablet welcome/dashboard/app-settings
screens inspected; compatibility preflight completed without booting or modifying
the installed VM. This is shared styling, not completion of every Figma flow.
Updated APK installed without clearing app data:
`F:\dt\UAVF-builds\product-ui-20261003\setup-shared-style-r2\WinAVF-test.apk`,
SHA256 `E11777CDD4C8194CFE5AEFF2E7A6B876FF7F67561980C2F1A34B4E89C1747E10`.
Java/signing PASS; all 32 non-UI baseline entries and 19 UI assets verified.

Firebase: user explicitly approved limited anonymous report writes. Published
rules in `u-avf-7481c` and enabled Anonymous Authentication in Console. Only create
of bounded schema reports at `compatibility_reports/{uid}/runs/{0..31}` is allowed;
client read/update/delete and all other paths denied. Source rules are in
`backend/firebase/firestore.rules`. APK REST client installed and actual device
submission PASS at 17:32:37 on 2026-10-03. Fixed a null appVersion causing Firestore
HTTP400 (unset Value). Anonymous Auth + immutable report creation now work.
Negative security tests, App Check and retention/privacy policy remain pending.
Anonymous identity churn is not prevented by the per-UID limit.

Storage expansion: stopped-only UI, journaled GPT/file growth, preserved partition
and disk identities, relaxed minimum-size audits and guest ext4 growth helper
implemented. Disposable sparse-disk test: 32→40 GiB, sentinel/GUID preservation,
shrink rejection and backup-table corruption detection PASS. Current installed
guest has NOT received the new growth helper; UI refuses expansion until a real
SESSION_INFO capability proves it. Do not label expansion end-to-end complete.
User disk/ISO/installed data were not resized or rewritten for these tests.
Latest APK installed: F:\dt\UAVF-builds\product-ui-20261003\storage-firebase-r2\WinAVF-test.apk
SHA256 DFFE446BE68D00C3AF575A79A0936CE5DCF86A2A2596DBD0E5267A18C547DD40.

Storage installer payload update — 2026-10-03: rebuilt the proven installer
prefix with EXACTLY TWO changed initrd files (uavf-control.py and
uavf-install-runtime.sh). Early CPIO, kernel, BOOTAA64 and GPT unchanged; production
display/audio/input sources unchanged. Runtime source audit and five mocked
storage-helper contract tests PASS, shell/Python syntax PASS. Post-install
idempotence now checks control payload byte equality, not merely its existence.
Reinstall stages control agent v2 with growth capability v1 automatically.
Full APK build/sign PASS:
F:\dt\UAVF-builds\storage-runtime-20261003\apk\WinAVF-test.apk
SHA256 2BE1CE81D7B7468B094B6C181A4B366EBF74443D61784ECB7A5748B90C0F71C1.
Old APK/prefix backed up in that parent directory. Reinstall and actual ext4
growth acceptance remain PENDING; do not erase or resize the user's current disk.
Next requested work: user-selected Android shared folder (real transport, not just
a picker), then genuine guest cursor in encoded capture/pointer capture mode.

Startup regression: full storage APK crashed on 17:45 launch in Typeface loading
(`Font asset not found product-ui/LexendDeca.ttf`). The ZIP contains the exact
working font bytes; deeper platform/packaging cause is not proven. Corrective
APK uses the proven working package baseline, updates only installer prefix and
control helper assets plus Java/UI, and provides font fallback in ALL UI font
load sites. All 51 preserved package entries / 19 UI assets audit PASS.
Candidate: F:\dt\UAVF-builds\storage-runtime-20261003\startup-fix-r2\WinAVF-test.apk
SHA256 14EAFA8260003ED557ECB47EBB7B088C841F4F3C3743345DF40356B79DD90829.
Installed with streamed/non-incremental install; actual launch PASS, workspace
dashboard visible and process remained alive (PID11153), no fresh AndroidRuntime
crash or font fallback warnings. New storage payload retained. No VM/disk mutation.

- 2026-10-03 UI wave: native Figma workspace home + OS/Image/Storage/Review.
  Device wizard navigation/CPU-RAM return path checked, no formatting or guest
  changes. Transparent original OS assets. Independent workspaces still pending.
- Loading correction: recovery not before 60 seconds, plus 30 seconds without
  evidence; no automatic stop or claim of a hang. Power dialogs modernized;
  ACK/rejection shown honestly, restart errors retain restart intent. Host
  lifecycle regression PASS; fresh device reboot/timeout acceptance pending.
- D: ran out of build space. New builds use F:\dt\UAVF-builds; no user images
  or GOOD baseline were deleted. No commit/push.
- Copy cleanup: hide stale log notices on page entry; serial/console messages
  stay in logs, not normal screen footers. Display uses one effective resolution;
  fallback choices shown only when Fast display is off. No idle1280x800 value
  masquerading as measured output. Removed long technical notes/history stub.
- Marker audit: current installed log omits Linux version; systemd status uses
  service progress lines. Parser now recognizes these. GDM-sharing witness and
  successful loginctl query confirm kernel/systemd prerequisites with provenance,
  not invented start timestamps. First frame/VM-stop completion visible450ms.
  Host lifecycle tests PASS; fresh on-device transition check in progress.
- Runtime panel: hide-button preference, selectable Ctrl+Alt+Shift+Esc/F12,
  original Esc chord always retained. Optional500ms hold at middle RIGHT edge
  then72dp swipe LEFT; Android exclusion limited to200dp vertical edge area.
- Other-version ISO support is NOT implemented: import/build/audits hard-code
  24.04.5 size/hash and temporary GPT trailer/prefix. Simply accepting26.04
  would be a non-working UI promise. Needs general boot/media preparation.
  Release-upgrade preserves disk but runtime/ABI compatibility remains untested.

- Preserve installed Ubuntu, P7/ISO/storage, VirGL/Mali, production H264
  1920x1200@60 and scoped safe-JIT workaround. No commits/push.
- Figma MCP accessible:74:10 is a PAGE, not a screen. Runtime designs
  369:123/173/223/273 read directly; do not treat page-context error as denial.
- Work order: real boot/reboot/shutdown/waiting UI -> independent workspace
  persistence/dashboard -> home/diagnostics/settings -> input/controls ->
  install/live/recovery -> app settings -> regression/visual QA.
- UI follow-up: no-scroll runtime layout, explicit green completed stages and
  independent ring motion. Setup status page now routes to real running session,
  diagnostics and recovery, with timestamped historical preflight and confirmed
  installed runtime. No fake formatted/progress state. Full multi-workspace and
  remaining Figma flows are still pending; this is not final release acceptance.
- Figma fidelity gate: Setup342:2 now uses native reference geometry, bundled
  Lexend Deca + OFL, and original individual glow assets. Installed and screenshot
  checked; all Setup controls fit. Boot screenshot confirms all7 lifecycle rows
  and footer within2560x1600, no ScrollView, observed rows green/check-marked.
  APK figma-setup-native SHA971C91CE...18D19DAE. Runtime/32 baseline entries
  unchanged; new UI-only assets added. Remaining screens still require faithful
  Figma transfer/QA (do not call old approximate UI visually complete).
- Stage1 installed-device checkpoint: RuntimeTransition model/view shipped in
  transition-r2 APK (SHA2026084E...B04BA5A). Host lifecycle tests PASS, all32
  preserved APK entries hash-identical to GOOD, signature verified/install PASS.
  Installed cold launch -> validated nonblack H264 desktop; reboot request ->
  immediate cover -> actual STOP_REASON_REBOOT -> new VM/new visible desktop;
  graceful shutdown -> immediate cover -> actual Power down/STOP_REASON_SHUTDOWN.
  Keyboard/touch used successfully. Source/display1920x1200 and MediaCodec
  callbacks reconnect with pending0. This is NOT a new sustained60FPS benchmark.
  Do not claim fresh glxinfo regression: command absent (same as prior baseline).
  Full GPU/app/network/audio matrix, live/installer, rotation/background,
  waiting actions and error-device QA still pending. Next major block:
  independent workspace registry + safely scoped storage/settings/launch routing.
- Hardware Vulkan remains blocked at host renderer/registration boundaries.
  Below is retained investigation evidence, NOT an instruction to resume it.

## Closed graphics investigation / preserved evidence

- Production encoded display 1920x1200 @60 accepted; performance work CLOSED.
- Audit Venus/current guest capsets and Mesa ICDs before changing GPU config.
  Preserve VirGL/Mali, installed user disk, P7 and official ISO. No hardware
  Vulkan PASS without hardware enumeration + workload + OpenGL regression.
- Venus also requires blob/host-visible mapping; prior gfxstream EFAULT is
  evidence, not proof every Venus implementation fails identically.
- Direct crosvm executable/version/read denied to shell and run-as on this
  stock build. Use actual guest DRM queries and host launch logs instead.
- SIGILL: collect PC/instruction/core/CPU HWCAP/build attributes per app;
  do not infer GPU cause or randomly mask CPU features.
- Current Mesa 25.2.8 Venus ICD present. DRM params 1..6 all true; capset mask
  4 means only VirGL2. Explicit Venus-only addition accepted by AVF/crosvm args,
  but shipped virglrenderer says "Vulkan support was not enabled in virglrenderer"
  and falls back to 2D. STOCK_VENUS_HOST_RENDERER=BLOCKED_BUILD_CONFIGURATION.
  Hardware Vulkan NOT PASS. A/B ended before Linux using app force-stop; no
  formatting or boot/runtime changes. Ordinary VirGL restored (CID2311),
  installed GNOME visible and encoded MediaCodec display reconnected.
  Evidence D:\UAVF-builds\vulkan-sigill-20261003\venus-host-logcat.txt.
- SIGILL localized: snap-store INDEX z4.s (04a14004), vkmark INDEX z3.s
  (04a14003), anonymous RX/JIT pages; both original core HWCAP excludes SVE.
  Exact opcode SIGILL on all 8 vCPUs. LLVM20 chooses cortex-x925, whose
  defaults enable SVE despite absent runtime feature. Same IR generates INDEX;
  explicit -sve,-sve2 removes it. Do not mask VM CPU/model.
- Scoped LLVM_CPUINFO (actual flags, generic JIT model) alone still SIGILL;
  with old shader cache disabled vkmark completes and snap-store survives
  20-second check. Clean no-debug confirmation also passes: bounded vkmark
  vertex workload/exit0, snap-store alive20s then intentional SIGTERM.
  Scoped production policy now staged in installed Ubuntu: LLVM20/X925/no-SVE
  guard, snap-store/vkmark launchers, fresh versioned cache (cache stays enabled).
  Cold/warm bounded tests pass; App Center desktop entry routes through launcher.
  VirGL Mali-G925 regression passes; Firefox stays alive, VS Code launch exits0.
  Live/install prefix source-exact audits PASS; safe-jit APK built and installed
  after confirmed guest Power down. Existing persistent data preserved.
  Updated APK normal boot CID2313: VirGL2 backend, installed Ubuntu starts,
  production H264 1920x1200 MediaCodec stream reconnects (46/46/46, pending0).
  This is a connectivity regression check, not a new sustained-FPS acceptance.
  gfxstream EFAULT audit: exact host size/GPA/pointer/backing absent from logs;
  reference kernel has multiple EFAULT branches. Next needs register-memory
  instrumentation or vendor trace, not random renderer flag combinations.
- Vulkan follow-up: old P37 SystemBlob was actually enabled and still EFAULT.
  New source finding: ASG initial HOST3D/mappable/blob_id0 ring is12288+1048576
  =0x103000 bytes; ExternalBlob selects SharedMemory vs aligned process memory.
  Historical no-UDMABUF left ExternalBlob enabled. One transient
  gfxstream_aligned_ring_probe A/B prepared; no production preference changes.
  Completed CID2321: actual host override ExternalBlob disabled; capset mask776;
  isolated Gfxstream ICD dependencies resolve, but vulkaninfo exit1 before
  device enumeration: AddressSpaceStream mmap fails. Matching host ResourceMapBlob
  still fails register_memory/EFAULT at offsets0/1060864/2121728. This backing
  alternative does not bypass the registration blocker. Earlier CID2317/2319
  had incomplete instrumentation and are not successful Vulkan tests.
  Direct /dev/gzvm open denied EACCES in shell and run-as;
  native access probe creates no VM and performs no ioctl.
  Hardware Vulkan still NOT PASS, vkmark uses lavapipe.
- Post-A/B rollback complete: reinstalled exact safe-jit production APK
  (SHA82A0B238...936ED52), CID2322 actual args VirGL2, GNOME visible,
  H2641920x1200 receive/decode/render reconnect and input accepted. This is a
  connectivity regression, not another sustained60FPS benchmark. Temporary
  ring-probe unit and enable symlink removed; systemctl reports not-found.
  Guest/host experiment evidence retained; no persistent disk/ISO rewrite.
  Vendor trace request: GFXSTREAM_MEMORY_REGISTRATION_ADDENDUM_2026-10-03.md.
- Fast trace feasibility completed on unchanged CID2322, no GPU restart.
  Three-second Perfetto capture succeeds (237 compact scheduler bundles), but
  setup marks printk/console unknown and raw_syscalls entry/exit failed.
  crosvm maps denied even under run-as; GenieZone formats/kprobe controls denied;
  dmesg denied. Current stock build does not expose the required registration
  parameters/kernel failure branch through the audited surfaces. Hardware Vulkan
  remains blocked pending instrumentable host/vendor trace, not a confirmed
  vendor-only root cause. Do not repeat the rejected trace/event configurations.
- Bundled Venus .so: shipped GPU builder has no renderer library/env/socket
  replacement endpoint. APK/virtmgr/crosvm separate SELinux domains. Upstream
  render-server != app-accessible API. No supported drop-in route evidenced.
- Own crosvm / external GPU renderer recheck: current device framework SHA
  8635B9E0...F6DD322 matches the captured API exactly. Existing reflected GPU
  builder has no render-server/library/socket handoff; AVF does not export raw
  VM/vCPU/RAM/MMIO/IRQ ownership. No supported app-side accelerator/renderer
  attachment evidenced. No new build or GPU runtime justified. Vulkan remoting
  over vsock would be a separate guest ICD + host server project, not drop-in
  replacement or a proven quick fix. Preserve scoped lavapipe fallback/VirGL.

## Current navigation/input regression checkpoint

- Background/rotation: prepared specialUse foreground VM-owner service with
  ongoing return-to-app notification, stops after real AVF stop; no auto-boot
  after process death. Android force-stop/system termination is not guaranteed
  survivable. Publication needs Play FGS review if distributed through Play.
  Surface callbacks detached on permanent close; resume reconnect deduplicated;
  parent resize/config changes refit 1920x1200 viewport without changing guest.
  Build, background-return and rotation runtime regression pending.

- Captured mouse fix: handle SOURCE_MOUSE_RELATIVE button-state transitions,
  scroll and drag; release held guest buttons on capture loss. Drawer preserves
  pre-open capture intent, so Release mouse is shown and does not recapture.
  Java/build/signature PASS; APK installed successfully, SHA256
  9FB274869A1BF5E9B7D5949265ACE1855F83AAA63C41A734985E295D05235F72.
  Physical mouse acceptance still required; no display/guest/disk changes.

- Dashboard workspace card now opens management without launching Ubuntu;
  explicit Launch/Return stays inside the workspace. Java/build/signature PASS.
  APK SHA256 64D6FCCE1FB6AE14DD0E8E78B8E2AFE6C1408E287538E5FB0AFC2B61040DF373;
  Installed successfully. Device UI PASS: Dashboard → tap card → workspace
  management with Settings/Diagnostics/Install & recovery/Back; VM stays stopped.
- User accepts non-Cmd physical input and Back protection. Optional, user-enabled
  Accessibility keyboard filter prepared for Cmd/system shortcut routing; physical
  acceptance still required. No automatic grant of Accessibility access.
- Encoded Surface recreation fix prepared: minimizing must reconnect the same
  encoded backend, not silently select raw. Device minimize/restore check pending.
- Previous duplicate launch encountered TAP collision while old crosvm remained
  active. Diagnostic app force-stop ended that orphan; no disk deletion/format.
  Next installed boot must check recovery after this unclean stop.

## Ordered production follow-up (2026-10-02)

- [ ] One existing encoded backend for installed/Live/installer; regression
  gate before input. Official stock Live lacks x264enc: bundle exact minimal
  encoder dependency payload, never replace system Mesa/GL or mutate ISO.
  Prepared unified APK 51648BFB770BB2730A98BC2196FE6C274D3DEDBA72C2F88C85D17D3DA22F4763.
  Both prefixes pass source/encoder-hash audits, original early CPIO,
  BOOTAA64/VMLINUZ/GPT preserved. Live has NO autoinstall.yaml.
  Installer prefix 9244277C...94F92D1, Live B9AB2B5D...DD189C7.
  Additive encoder uses isolated libx264 + GStreamer x264 plugin from exact
  installed Ubuntu packages; copyright files included. Before publication,
  satisfy corresponding-source/GPL redistribution obligations (APK proprietary
  license must not remove these third-party rights). No publication authorized.
  Original prefixes backed up in D:\UAVF-builds\encoded-display-20261002\unified-prechange-assets.
  Runtime regression NOT PASSED yet. Awaiting graceful poweroff; logind session
  stop currently has its normal 90s timeout (Steam was running). No force kill.
  Installed shutdown finished Power down. First isolated Live run failed before
  encoder activation: initramfs has no `install` command. Fixed common staging
  to mkdir/cp/chmod (BusyBox-compatible); rebuilt both audited prefixes.
  Live corrected prefix 9326300835130ED2FCF188EE8128D49040E86E928A65D2E4209AB8546428EA4C;
  installer AE072EA22DA95E39C2038B5F22531FAA83C900686F2C70A356139581F9A89A6A.
  Failed Live's serial saved as unified-live-first-failure-serial.log; stopped
  ONLY that disposable VM via app force-stop (no installed disk was attached).
  Corrected APK installed: 9A619E642F6AE40D6ECDD7A60F12AD61DF270982D71DCA058BEBEEE1650F7F83.
  Live runtime PASS: ENCODED_RUNTIME_STAGED=PASS, 4055 active, x264 factory
  loads its isolated lib successfully; real GNOME and Ubuntu Setup language
  screen visible through c2.mtk.avc.decoder. Temporary vda has ONLY platform
  and ISO (3.8 GiB), installed user disk was not attached. Same capture source
  explicitly refuses non-VirGL; no raw fallback used. Evidence: unified-live-audit.json,
  unified-live-pass-serial.log, unified-live-encoded-report.txt, installer-ready PNG.
  Full fresh installation with new payload NOT rerun; installer target bootstrap
  exact-source audit passes, display in actual installer window passes.
  Installed startup/display/input regression PASS: same guest capture hash,
  1920x1200, real user session/desktop, >3100 frames decoded through MediaCodec;
  journal confirms virgl (Mali-G925-Immortalis MC12). Known lifecycle issue:
  Surface destruction switches to fallback, not a guest encoder failure
  (Android closes fd; guest deactivates cleanly). Handle in lifecycle stage.
  Fresh install end-to-end has NOT been repeated. Display gate permits input
  work; no claim that new payload is fresh-install release-qualified yet.
- [ ] Input: Meta left/right, modifiers, Samsung keyboard Back distinction;
  Android Back preserved, One UI Alt+Tab routing separate.
  Existing Cmd mapping already Super_L. Expanded left/right/repeat tests PASS.
  Samsung keylayout maps scan125/126 Meta and158 Back. Added physical keyboard
  XF86Back routing and public OnBackInvoked callback (Android16 bypasses legacy
  Back handling). APK B0892ADDF3DBFCB1675085DF44987A4D2E3BFD43AF561F1FF63CC4EBB6C0CD77
  installed after verified Power down/no crosvm, runtime regression pending.
  Physical Samsung key acceptance is NOT
  proven by adb-injected key tests. Vulkan/lifecycle implementation not started.
- [ ] Hardware Vulkan feasibility: retain production VirGL; previous gfxstream
  blob/register_memory EFAULT remains relevant. PASS needs vulkaninfo AND real
  hardware workload; software llvmpipe is not PASS.
- [ ] Lifecycle screens: real markers/no percentages; boot until valid frame,
  immediate stale-frame hiding on shutdown, reconnect across reboot.
- Installed encoded desktop accepted by user; menu-tail fix accepted. Left-edge
  cosmetic clip included in unified installed APK. Preserve user data/P7/storage.

## Current priority override: encoded display (UI paused)

- User accepted the current ~57–58 actual presented FPS result. 59.9 is the
  passive source cadence, not a visible-FPS guarantee. Stop further FPS research.
- Current task: installed Ubuntu FIRST, user acceptance, THEN installer/Live.
  Additive UVF1/4055 service installed and enabled; original raw service retained.
  Normal viewport integration, existing UIN1 input, no test timer/window, and an
  explicit fallback toggle are being validated. Do not mark accepted yet.
  Deployment evidence: D:\UAVF-builds\encoded-display-20261002\installed-update-report.json.
  Original Live payload source audit passes; installer/Live/ISO/disk untouched.
- Installed viewport regression identified: FrameSurfaceView's opaque black
  background hid the correctly decoded Surface. Encoded mode now makes only the
  input overlay transparent; fallback retains its black background. Candidate
  installed-default-r4 signed/installed, SHA256
  DCEA1484FC679A193A391A1886C520062C722A447C8F4C65B754DF589C3E5F80.
  Normal guest shutdown before update was verified by Power down/no crosvm.
  Initial additive guest payload deployment passed; ongoing first normal boot
  acceptance must confirm visible colour, input and indefinite stream.
- User acceptance: most interaction and YouTube stable; context menus and
  GNOME overview visibly lag, occasional ~20s video dip acceptable to user.
  Android sample has pending=0 and receive→render ~8ms on static desktop.
  Code audit identified up to200ms async-PBO tail wait after damage stops.
  Prepared bounded350ms post-damage burst (one60Hz interval idle fallback
  during the burst) to flush animation tails, then resumes200ms static heartbeat.
  Guest runtime v2 DEPLOYED/PASS; capture SHA256
  7C10781572BFC73E329D598067FB268A3EA31528755AA23B40A77E707231B202.
  Evidence: installed-update-menu-tail-report.json; previous addon backed up
  by installer. Menu improvement still NOT VALIDATED by user.
  APK installed-default-r5-menu-tail installed successfully after guest poweroff
  (no crosvm remaining), SHA256
  ED21D10AE6B234E7A0B573689A7F25BBFB22DB5099D0C918A6AD36448FF140D6.
  VM left stopped for user menu/overview acceptance. Live/installer unchanged.
  User subsequently reports menus OK after r5; remaining artifact is a thin
  asynchronously updating left-edge column. Screenshot preserved at
  D:\UAVF-builds\encoded-display-20261002\left-edge.png. Encoded Surface active.
  Origin (guest capture vs codec/Surface boundary) NOT localized; do not mask
  by cropping or claim fixed. No runtime interruption for this observation.
  User explicitly approved cosmetic crop afterwards: r6 clips one source
  column from encoded Surface only (ceil(viewWidth/1920) physical pixels).
  No scale/translation/input-coordinate changes, no guest/codec changes.
  This masks the artifact, not its root cause. Runtime verification pending;
  current user VM preserved while APK builds.
  Burst duplicate frames are not evidence of unique-content FPS. Periodic
  video dip and missing-menu-damage alternative remain unlocalized.

- 2026-10-02 next checkpoint: fullframe-glx-i420-guest120 completed.
  Exact crosvm virtual-refresh120 confirmed, xrandr1920x1200@90 confirmed.
  Common20s source59.85/changed59.75, send59.85, decode59.80,
  actualSurface57.85, per-second55..60; inclusive latency49.47ms/p9559.76ms.
  Higher virtual refresh did NOT improve the source cadence; do not keep
  increasing APK refresh caps. After a later user VM restart, CID2291 is
  running default virtual60; do not misattribute its evidence to guest120.
  Real ordinary-window motion on CID2291: source58.60/changed58.55,
  actualSurface57.05, per-second54..60, largest present gap91.67ms.
  Thus neither sustained60+ nor stable55-floor production acceptance passes.
  Both rollback to normal display PASS; GPU luma/chroma validation PASS.
  Preserve best bounded GPU-I420 prototype; it is NOT yet normal runtime.
  First passive compositor-only audit (without capture/encode) found59.95
  DAMAGE/sec despite90Hz reported by Mutter. Its initial root geometry raced
  to1280x800, so do not label it validated1200p proof. Prepared corrected
  geometry-wait audit + read-only GLX MSC rate query to distinguish compositor
  FrameClock/GLX-vblank pacing from capture costs. Upstream Mutter X11 view
  defaults60, but presentation feedback can update it: NOT a proven hard cap.
  User still wants stable60+ checked, not a fabricated success from repeats.
  Corrected passive audit COMPLETED after reconnecting the existing raw client:
  compositor-mutter-config-result.json, CID2291, libmutter46.2 Ubuntu. Temporary
  ApplyMonitorsConfig(method1) sets1920x1200@90, scale1.0; GNOME confirms current
  mode90, root geometry verified1920x1200, full-frame fixture verified, no capture
  or encoding active. DAMAGE59.90/sec, seconds58..61. Both mode/socket rollback
  PASS. GLX_OML_sync_control present but foreign-stage glXGetMscRateOML returns
  false; no actual MSC rate inferred. Thus the remaining source ceiling exists
  before capture, NOT solely in shader readback/encoder/Android. Next targeted
  audit: Xorg/Mutter/VirGL actual vblank/FrameClock feedback, not more fps caps.
  Correction: upstream view's default60 alone is NOT proof of a fixed ceiling;
  Cogl output feedback can update FrameClock refresh. Do not blindly patch that
  default or restart GNOME without identifying actual feedback. Probe failures
  (Fixture not ready/root size race) are INVALID performance runs, archived.
  Passive audit is diagnostic-only; normal fallback client must reconnect after
  frame.socket pause (encoded dialog open/close does this without VM restart).

- Latest stage boundary: GPU I420 + compositor-stage DAMAGE events + TWO
  isolated pixmap/PBO slots. Each slot is consumed before its pixmap is reused;
  one pending GPU readback, bounded appsrc/encoder queue. CPU fence wait fell
  from3.46ms to0.032ms. fullframe-glx-i420-async common20s: source/changed59.80,
  sent/decode59.75, actualSurface58.60 FPS, seconds56..61. Capture->send
  acquisition-inclusive51.52ms/p9561.10ms. No sustained60 claim. Previous
  polling GPU source63.30 presents contains repeats (changed58.30), do not
  substitute that figure for unique-GNOME FPS. All fallback rollbacks PASS.
  Found APK virtual DisplayConfig.setRefreshRate hard-coded60, separate from
  Android probe Surface120 and guest xrandr90. Prepared isolated intent override
  encoded_guest_refresh_hz={60,90,120} for managed Ubuntu config only;
  production/default60 and Windows branch unchanged. One graceful restart
  needed to test virtual-scanout120; preserve persistent disk and installed data.
  GPU shader output now explicitly tagged bt601 in appsrc caps (limited range),
  consistent with validated conversion; this metadata change still needs runtime.
  guest120 APK build/signature/install PASS:
  D:\UAVF-builds\encoded-display-20261002\guest120\WinAVF-test.apk,
  SHA256 A2D8DAC9EEC19895AF5B57EA73FB763B2DE7C1591E5E59809F47D24471717650.
  Previous display120 APK retained and SHA rechecked. Guest clean Power down
  confirmed, no crosvm process before update. New launch logs virtual refresh
  request120 (17:24); higher actual guest cadence still NOT proven.

- New isolated source prototype (2026-10-02): OWNED X pixmap root copy,
  GLX texture import -> VirGL/Mali shader packs limited-range BT.601 I420
  -> PBO readback -> existing x264/UVF1/4055/MediaCodec/Surface pipeline.
  No X redirects/server grabs; no GPU/firmware/ISO/userdata changes.
  CPU source-pixel validation PASS: luma mean error0.248, U/V<0.5 at1200p.
  Static feasibility: RGBA read issue19.249ms, packedI4205.255ms;
  this alone is NOT visible-FPS proof. GLX named compositor pixmap unavailable,
  so the prototype explicitly copies the visible root into its own pixmap.
  End-to-end fullframe-glx-i420 common20s: source62.95, sampledchanges54.30,
  sent/receive62.90, actualSurface62.00 FPS; seconds54..69. Not sustained60
  and not unique-GNOME60. Acquisition-inclusive capture->send38.705ms;
  do NOT compare directly with prior acquisition-exclusive12ms values.
  Current prepared specific follow-up: same source + temporary guest90Hz,
  to test compositor cadence now that CPU screencast recording is removed.
  Production path still unchanged, raw fallback restored after bounded tests.

- 2026-10-02 latest bounded Mutter profile COMPLETED after user launched guest
  command; host connection and evidence collection autonomous. Evidence:
  D:\UAVF-builds\encoded-display-20261002\fullframe-profile-{guest,android,sf,summary}.
  Common20s full-screen1920x1200: source/changed52.35, encoded/sent52.30,
  Androidreceive52.30, decode52.35, actualSurface52.25 FPS; per-second47..55.
  Sysprof49,828 records: ScreenCastStreamSrc::record_to_buffer1047 calls,
  mean16.746ms/p9521.338ms/max35.815ms. FrameClock::dispatch mean1.395ms,
  paint_to_framebuffer0.107ms. This localizes expensive work to CPU screencast
  recording, NOT normal compositor paint or Android presentation. Does not
  yet isolate GPU readback vs synchronization vs copies inside record_to_buffer.
  Capture->send AFTER source acquisition mean12.206/p9516.767ms; do not add
  overlapped pipeline costs as if all stages were sequential. No competing RFB.
  Stable60 NOT achieved; best prior threads4 run remains52.95/minimum50.
  Next change must target the measured screencast readback/sync boundary;
  no further FPS-cap/RFB/encoder search without new evidence. Fallback restored.

- Latest actual common 20-second measurements (2026-10-02, 1920x1200):
  RecordArea source/decode 53.75, unique Surface presents 50.15 FPS;
  temporary RecordMonitor90 52.65/49.90; scraper pause 50.45/48.10.
  Neither latter A/B improved performance; do not integrate them.
  Native ximagesrc source/decode 59.80/59.85, unique presents 52.30 FPS,
  capture-to-send mean 12.597 ms / p95 17.450 ms. Poll duplicates not yet ruled out.
  All results archived in D:\UAVF-builds\encoded-display-20261002.
  Current GLX screencast DMA-BUF negotiation failed in both tested formats;
  no zero-copy proof. Stable fallback restored after every completed run.
- Latest explicit autonomous authorization permits ordinary ADB guest-terminal
  testing; it is now accepted and working. Earlier denied/manual attempts below
  are historical, not a current blocker. No Android root or security weakening.
- Next isolated gate: sampled source content changes + optional 120-Hz Android
  probe window, since previous probe Surface used a 60-Hz hint and coalesced
  buffers. display120 APK build/install PASS, SHA256
  CAEB605FE2ED42D7563DC6554904DD1EEE81286B5C04162F35BB7845A05431FB.
  Graceful Ubuntu shutdown PASS before update. No production 60-FPS claim yet.
- display120 completed: source 61.30, encoded/sent/received/decode 61.35,
  distinct actual Surface present timestamps 60.05 FPS over a common 20s window.
  SF period 8.333 ms confirms the 120-Hz diagnostic mode took effect.
  IMPORTANT: sampled changed-content rate only 44.75 FPS; this is NOT unique
  GNOME 60-FPS acceptance. Actual queried window positions change ~51/sec;
  capture sampling/compositor cadence remains the boundary. Queue 0–1,
  capture->send mean 10.574 ms, p95 13.538 ms; no competing RFB client.
  Evidence display120-{guest,android,sf,summary}; normal raw fallback restored.
- Prepared source-fps=120 option (default still90) for same ximagesrc pipeline.
  The command to fetch/run this next test was rejected by tool policy BEFORE
  execution. Do not bypass the rejection through another command mechanism.
  This test is NOT run; no source120 evidence. Temporary delivery server closed.
  Current blocker is autonomous guest-command execution, not encoder/decode.
- Renewed user objective: stable60 with full-screen updates, not just window
  motion. Same source120 launch retry denied before execution; no new runtime.
  Extended saved-evidence summary: display120 one-second presents range56..65,
  p95 present gap25.007ms, maximum33.344ms. Thus average60.05 is neither a
  sustained60 floor nor a full-screen workload proof. Source sampled changes
  remain44.75/sec. Next acceptance requires a full-screen changing captured
  scene, matched content identities and at least20s common-window measurement.
- Manual guest start allowed by user; host connection/measurement autonomous.
  source120 completed: source52.60, send/decode52.55, actual presents52.05,
  sampled changes37.35; one-second presents47..58. No improvement, no integration.
  Prepared bounded --full-frame diagnostic: temporary managed fullscreen window
  pans a captured desktop texture, all1920x1200 pixels blitted each update,
  resource cleanup in finally, geometry checked. This is a full-frame stress
  workload, NOT proof of interactive GNOME60. Python compile PASS, runtime pending.
- First full-frame run completed: fullscreen geometry [0,0,1920,1200] PASS,
  source20.40, sent/decode20.45, actual presents20.40, sampled changes19.90.
  Late steady intervals16..24 FPS; early preparation contaminates first interval,
  so do NOT call average20.40 a clean steady-full-frame throughput proof.
  Capture->send mean14.795/p9520.751ms excludes source acquisition wait.
  Evidence fullframe-{guest,android,sf,summary}; ordinary display restored.
  Corrected harness to prepare fullscreen BEFORE measurement and request
  compositor participation with EWMH bypass hint2 (0 is only default policy).
  Added producer blit+sync timing. Next prepared source A/B: same fullscreen
  texture workload through existing Mutter/PipeWire instead of Xorg root capture.
- Corrected fullframe-pw completed: preparation outside common20s, actual
  fullscreen1920x1200, producer120 updates/sec (blit+sync mean0.775/p952.498ms).
  Source52.75 AND sampled changes52.75; send52.75, decode/present52.70.
  Per-second actual presents44..58, so stable60 NOT met. Capture->send
  mean14.609/p9519.264ms. Caps advertise max-framerate60 (RecordArea).
  Next minimal gate: same corrected fullscreen test with valid temporary90Hz
  RecordMonitor capture. Existing small-window90 test is not a fullscreen proof.
  All results archived fullframe-pw; fallback restored, installed data unchanged.
- fullframe-pw90 INVALID as changing-workload evidence: source49.15 but sampled
  changes0.00. Do not call this a fullscreen throughput result or infer90Hz
  viability. Added non-uniform desktop texture validation, and pre-mode-switch
  fixture reuse for the next90Hz probe. This also avoids scoring blank fixtures.
- Autonomous threads4 A/B completed: source/changes/send/decode53.00,
  actual presents52.95, every1s interval50..57. Capture->send mean11.398ms,
  p9515.665ms, verification0.807ms average. Improved processing latency and
  measured50-FPS floor, NOT stable60 acceptance. Normal display restored.
- Tried executing the newly prepared valid-fixture90/threads4 test ourselves
  as requested; launch rejected by tool policy before execution. No new runtime
  result. User command needed only for this denied guest start; host measurement
  remains autonomous. Python compile PASS, server/reverse remain ready.
- Valid fixture90 completed: 1168 sampled texture colors, changes/source50.40,
  decode50.40, actual presents50.25, one-second42..58. Caps max90 confirmed;
  raising cap did NOT improve fullscreen capture. Do not integrate90Hz.
  Best retained full-frame candidate remains default RecordArea + threads4:
  actual52.95, one-second minimum50, new sampled content53.00.
- Read-only profile inventory completed autonomously: perf/strace/gdb/bpftrace
  installed; org.gnome.Sysprof3.Profiler Start/Stop FD interface exposed in
  current GNOME. No packages installed, security settings unchanged.
  Upstream Mutter46.2 CPU-buffer capture invokes clutter_stage_paint_to_buffer;
  need measured marks before claiming render/readback is the remaining cause.
  Prepared --profile-mutter bounded Sysprof capture and duration-mark summary
  in the same fullscreen test. Compile PASS; attempt to launch ourselves denied
  before execution. Profiling runtime pending; manual guest start only needed.

- User resumed H.264 performance work, target sustained 50–60 visible FPS at
  1920x1200. Preserve stable raw/RFB fallback, installed disk, P7 and official ISO.
- Latest retained quality control: explicit x264 maximum bitrate 32000 fixed
  blocking artifacts; this is not sustained throughput acceptance. Best previous
  common-window source/sent/decode ~51 FPS; physical >=50 FPS remains unproven.
- Prepared one clean quality+cadence run: same native GStreamer/4055/MediaCodec,
  fitted ordinary GNOME window, 120 movement requests/sec with actual-position
  trace (requests are NOT rendered frames). No architecture or encoder changes.
- 2026-10-02 automated guest terminal command rejected by tool policy. Test NOT
  executed, no new FPS evidence. Do not bypass rejection or claim improvement.
  Temporary delivery server/reverse closed; running normal VM was not stopped.
- Subsequent user manually fetched/started the prepared script. Guest 4055
  accept timed out: source/encoded/sent all ZERO. Android intent did not open the
  probe. Existing onNewIntent handler is present; do not claim missing-handler
  root cause. Added diagnostic logs only, kept encoding architecture unchanged.
  Ubuntu gracefully powered down before APK update (serial Power down verified).
  New diagnostic APK build/install PASS: apk-intent-log, SHA256
  B6E844A8C113CBB136A3D8CBAEEDBD7286E52D7F74294D877124B35692D68DEF.
  Resuming the same installed workspace; next gate is observed probe-request log
  plus successful 4055 connection, then one common 20-second FPS measurement.
- Explicit `am start --activity-single-top` now produces the expected
  `UAVF-H264: New intent: encoded=false` log. Ordinary am-start warning was not
  evidence callback ran. Use explicit single-top for the next encoded request.
  Same persistent Ubuntu booted back to desktop; guest test must be manually
  started again after /tmp was cleared by normal shutdown. No new FPS result.
  `connect-timeout-guest.json` preserves failed connect report (all stages zero).
- Next manual attempt successfully connected Android/4055 and clock sync
  (+/-0.328 ms). It stopped BEFORE capture: sudo -n could not stop the competing
  frame socket after reboot cleared cached authentication. `sudo-preflight-guest`
  preserves report (all frame stages zero). Not a GPU/codec/FPS failure.
  Normal display restored. Add authentication preflight before listening; user
  must perform sudo -v in the same terminal, then repeat the identical test.
- Latest retry still had no listening guest process: terminal shows the old
  script finished with STREAM_REPORT_SAVED; Android stayed connecting, all
  counters zero. No new capture/FPS evidence. Normal display restored, VM kept.
  Clock-disconnect report archived separately. Prepared guest preflight plus
  bounded retry of disconnected pre-stream clock handshakes; user must fetch
  the updated script, sudo -v, then run. Do not reuse the already-ended process.
  The new handshake logic remains runtime-unverified.
- Subsequent connection and clock handshake PASS (+/-0.650 ms), competing RFB
  connections zero. Test stopped before capture because /tmp/fps-scraper-ab.py
  was absent. missing-helper-guest/Android reports retained; all frame stages
  zero, NOT an FPS result. Moved helper import to preflight before connecting or
  stopping stable display. User must fetch BOTH diagnostics files after reboot.
- User requested fully autonomous work, no further manually pasted diagnostics.
  Paused encoded tests to restore baseline: display/control became unreliable,
  serial shows repeated RFB reset/reconnect, crosvm still running. Root cause NOT
  proven. Saved freeze-serial.log and freeze-frame-report.txt. Graceful shutdown
  timed out; explicitly force-stopped this session (no disk deletion).
  Fixed probe terminal state: error/EOF now dismisses its overlay automatically
  before restoring raw client. Build/install PASS, probe-clean-exit APK SHA256
  249E7534B9DBD5F2ABB148B99AED959369DB81DD54AFC062644C43FCF4CC8AE5.
  Normal installed Ubuntu recovery PASS: control Connected, GNOME visible,
  Files opened via Android input and received/prepared/drawn frame counts
  increased 3 -> 30. Evidence normal-reboot.png/normal-input-check.png. This
  proves live display/input recovery, NOT sustained FPS or root-cause fix.
  Temporary HTTP delivery and adb39054 reverse removed. VM left running normally.
- UI work retained locally: segmented RAM/CPU/resolution controls, compact control
  center, real preflight stage results and permission checks, launch-only checksum
  bypass excluded from diagnostics. Build PASS; full UI/runtime acceptance pending.
  Latest saved APK: D:\UAVF-builds\vm-manager-20261001\ui-verified\WinAVF-test.apk
  SHA256 1F330F93AE311E7F537F8A0CF139B0A72D0C3ED92123162B62BAD9385F921242.
  This latest candidate was NOT installed before user changed priority.

## Active stage: VM manager and Figma UI (display frozen)

- Preserve stable Ubuntu/RFB/WAVF, installed userdata, official ISO and P7.
  H.264 remains an internal experimental backend; no further FPS research.
- Backup of installed working APK: D:\UAVF-builds\vm-manager-20261001\pre-manager-working.apk
  SHA256 D3BBE6670F9E80C8591CC2ECECA4DAC459C5C639B28C3AC630DF0121357A5C9A.
- Lifecycle model and bounded UCTL v1/4056 implementation: host tests PASS;
  APK build/install PASS. Agent HELLO/SESSION_INFO reconnect PASS; Android
  graceful Shutdown PASS (systemd unmounts, Power down, crosvm exits). Android
  Restart automatically boots same persistent workspace and reconnects4056 PASS.
  API correction: getStatus()/STATUS_* (not getState()). Force/timeout/Activity
  recreation acceptance still PENDING.
- Control agent included in existing initrd/live hook/late-command bootstrap;
  offline exact-source, shell syntax, unchanged GPT/kernel/launcher audits PASS.
  Integrated APK and clean-install runtime acceptance PENDING. No install PASS
  claim based only on packaged source. Firmware/official ISO unchanged.
- Fix stale control-client ownership across reboot; keep installer handoff higher
  priority than normal reboot routing. Power ACK is not proof VM stopped.
- Next gates: graceful shutdown/reboot -> automatic bootstrap inclusion -> real
  RAM/CPU/display settings -> toolbar/input/clipboard -> Figma flows -> acceptance.
- Figma direct MCP accessible again: page74:10 metadata and Dashboard/Running
  Controls context/screenshot read. Full screen mapping/implementation PENDING.
- No commits, publishing or release until license resolved.

- Matched H.264 artifact investigation CLOSED: one test + one local-fix control.
  Clean BGRx/I420 -> blocky software decode -> same blocky Android frame proved
  encoder-quality origin. Explicit bitrate=32000 fixes default 2048-kbit/s
  maximum in pass=qual. Control final AU 300 / PTS 8689226542 is clean in local
  decode and Android; all 301 frames received/decoded/rendered callbacks.
  H.264 remains EXPERIMENTAL, not production and not a 50/60-visible-FPS proof.
  Stable display restored; temporary server/reverse closed. No more FPS work
  this stage: return to primary app/release checks. Evidence preserved under
  D:\UAVF-builds\encoded-display-20261001 (matched-noise/control reports, PNGs).
- Measurement correction: moving near-fullscreen window is WM-clamped.
  `surface-present` actual position changes 30.64/sec vs source 29.75 FPS;
  `surface-cadence` changes 54.32/sec vs source 51.20 FPS. Sixty movement
  requests/sec are NOT sixty real desktop changes. Older SurfaceFlinger
  sampling missed ring history; its physical-present figures are lower bounds,
  not exact throughput. New fast sampler is prepared/used for surface-present.
  Latest installed diagnostic APK: apk-local-present, SHA D3BBE667...57A5C9A.

- Mandatory isolated H.264 test COMPLETE (one synchronized 20s window): raw
  Android client disconnected, `winavf-frame.socket` and exact active instance
  temporarily stopped, zero established RFB connections. Source/encoded/sent/
  Android received/decoded all 28.65 FPS; sampled SurfaceFlinger unique presents
  28.10 FPS (lower bound: collector missed ring history). Capture->send
  mean 11.60 ms, P95 15.02 ms. Subsequent actual-position tracing supersedes
  the initial source-blocking inference: the test trajectory was WM-clamped.
  Normal fallback restored; installed disk/platform untouched. Evidence:
  `D:\UAVF-builds\encoded-display-20261001\surface-fixed-summary.json`.
  Supersedes the earlier launch-blocked status below.

- Encoded display proof now shows real GNOME through x264 -> UVF1/4055 ->
  MediaTek AVC decoder -> real SurfaceView. Native GStreamer removes Python
  full-RGB copies/FFmpeg pipe; active mean ~37.25 FPS, peak ~45, capture-to-send
  ~14.8 ms; all 958 received frames have decode/render callbacks. No 50-visible
  FPS claim. First blocker is remaining source rate/parallel fallback capture,
  not encoded vsock throughput or Android decoding. Final no-parallel-raw test
  is prepared but its launch is tool-policy blocked. Normal Ubuntu remains
  running. Resume details and exact candidate/source discrepancy are recorded
  in `ENCODED_DISPLAY_FEASIBILITY_2026-10-01.md`; do not bypass tool denial.

- Software H.264 first feasibility gate PASS: actual 1920x1200 GNOME corpus,
  x264 ultrafast/zerolatency two threads ~135 encode FPS (~1.74 busy cores);
  RGB->I420 separately ~130 FPS. Short ~4.4s corpus run, NOT visible-FPS proof.
  Proceed directly to bounded H.264/4055/MediaCodec Surface prototype. Keep
  RFB fallback and installed userdata intact; do not reopen hardware encoder
  fishing or start RGB565/raw directions unless this software path fails.

## GOOD baseline and next work

- Encoded display feasibility completed: Android MediaTek AVC/HEVC codec
  configure/start PASS in shell; guest VAAPI initializes on VirGL/Mali but
  exposes ONLY `VAProfileNone/VideoProc`, no H.264/HEVC encoding. No virtio-video
  device/launch argument/config selector. Hardware encode BEFORE vsock blocked
  in current contract; Surface decoding is API-supported, not runtime-proven.
  Preserve raw fallback; do not spend another series on raw 60 FPS. Next option
  is one bounded native CPU x264 feasibility proof, not a claimed 60-FPS fix.
  Diagnostic vainfo install also updated six Mesa dependency packages .2 -> .3;
  recorded in evidence. Details: `ENCODED_DISPLAY_FEASIBILITY_2026-10-01.md`.
- Native numeric-ARGB pixel copy integrated and installed in APK
  `DB2E341E...503CA4F` (`D:\UAVF-builds\display-lz4-20261001\apk-native-pixels`).
  Device startup pixel/channel + bounded LZ4 parity PASS; Java fallback retained.
  1920x1200 whole-frame test: preparation ~2.0 ms, CRC ~0.07 ms, LZ4 including
  allocation ~7.1 ms; active Android interval 27.72 drawn FPS. Capture/send
  ~25–32 FPS, no socket backlog in this run. Different window/content from
  earlier comparison: preparation improvement is observed, sustained FPS gain
  is NOT proven. 40–50 full-frame target remains open. Production scraper/RFB
  self-restored; no production Mutter profile promotion. Evidence below.
- Storage cleanup 2026-10-01: 13 named obsolete tablet test images removed;
  about 50 GiB reclaimed, /data now 50 GiB free. Persistent disk, official ISO,
  P7/GOLDEN references and Windows baseline preserved. Native receiver APK
  FE3BA62B...87978FE installed; device bounded-decoder parity PASS.
- Controlled comparison now supersedes a fixed ~30-FPS GNOME-source ceiling:
  same 1200p window trajectory gives source-only 53.90 FPS, full-pipeline source
  50.30 FPS, send 32.25 FPS; Android 34.50 then 29.90 drawn FPS. Async socket
  writer proof encodes ~44–54 FPS but Android remains ~31 and writes wait
  ~27–34 ms. 40–50 full-frame target NOT met. Keep production RFB fallback;
  next isolate Android CRC/LZ4/pixel preparation costs, not firmware/GPU/image
  changes. Evidence and precise caveats in `DISPLAY_1200P_AB_2026-10-01.md`.
- Current full-frame performance: one native-receiver RecordArea run produced
  ~23–34 guest frames/sec, Android active interval ~29 decoded / ~29 drawn.
  40–50 sustained full-frame FPS is NOT achieved. Buffer lifetime test completed:
  705 source / 705 sent, zero drops, ~21–31 active source FPS, Android middle
  interval ~26 drawn FPS. No gain; capture source is the immediate bottleneck,
  not proven to be a specific GPU/PipeWire cause yet. Original RFB/scraper and
  1280x800 restored automatically. Old guest bridge retry lifetime also needs
  a targeted lifecycle repair before more reconnect tests. Details in
  `DISPLAY_1200P_AB_2026-10-01.md`. No further image/profile series or commit.

- User confirms complete installation, stable installed GNOME, working VirGL,
  one real GDM/Xorg session and scraper/RFB/WAVF/4052/Android display. About
  720p/30 FPS is the accepted fallback. Do not reopen boot/install/storage/GPU.
- GOOD APK/runtime/source backup: `D:\UAVF-backups\GOOD-installed-720p30-20260930`;
  APK SHA `72AD2E18...BCF491`. No disk/user-data backup is claimed.
- [x] Task 1: keyboard down/up + modifier state, Ctrl/Alt/Shift/Super, navigation
  and function keys; distinguish normal forwarding from Android-reserved keys.
  Candidate adds stable key-up identity, modifier reconciliation and release
  on focus loss/panel opening; offline state tests PASS. User confirms shortcuts
  work on installed candidate `C5C88496...BE6031D`. Android-reserved combinations
  remain dependent on Samsung system dispatch; do not claim interception privileges.
- [x] Task 2: bidirectional text clipboard, bounded independent control
  channel, no feedback loop and no contamination of WAVF frames.
  UCIP v1 / vsock 4054 prototype prepared; optional Android setting defaults OFF.
  Java/Python UTF-8, multiline, malformed/truncated/oversized packet tests PASS.
  GTK owner-change event agent and additive service installer are prepared;
  installed APK `0F21EB6D...EC23DF7`; guest file SHA
  `0A1901B37E9DA7208A6D46AF429259CB9B0DE2A8F87328A1D7FC6980895EDA76`.
  Runtime: GTK READY at UID 1000 / DISPLAY :0, Android connects to 4054.
  Per-user GNOME autostart add-on installed successfully without sudo or changes
  to boot/install/display. User confirms clipboard works after being asked to
  test both directions. UTF-8/multiline and bounds have offline test coverage;
  next-login autostart acceptance and clean-user APK provisioning remain pending.
- [ ] Task 3: at most three feasibility-audited display architectures; choose
  one measured improvement toward 50+ FPS. Preserve 720p fallback. Check actual
  shipped crosvm/device API permissions before claiming hardware encode.
- Current target: sustained 50+ Android-drawn updates/sec at 1920x1200 (16:10),
  not a synthetic drawable peak. User observes ~30 FPS at 1280x800, ~half at 1200p.
  One reversible scraper A/B completed: exact installed defaults PollingCycle=30,
  MaxProcessorUsage=35, FrameRate=60; overriding 8/100/120 did not materially
  solve performance. Normal-window motion at 1200p stays ~17–18 Android FPS;
  350–500 RFB rectangles/update, bridge acquisition+encoding ~45–70 ms,
  vsock write ~1.5–2 ms, Android preparation ~3–5 ms. Original scraper service
  and 1280x800 mode restored after the A/B. Do not confuse these with isolated
  local RFB profile results: ~55.6 FPS at 800p / ~28.9 at 1200p without Android
  output. Whole-delta native LZ4 + compatible Java decoder tested: real GNOME
  PASS, full-path intervals ~20–26 FPS with one ~30 FPS interval; 50+ NOT met.
  Experimental service overrides removed; next stream uses original GOOD bridge.
  Current stream may still use the candidate until reconnection. APK decoder is
  backward-compatible. Report: `docs/DISPLAY_1200P_AB_2026-10-01.md`.
  Distinct compositor/PipeWire branch: real non-black BGRA monitor frames proven
  at 800p and 1200p. Concurrent 1200p ordinary-window motion ~34 source samples/s,
  NOT Android present FPS. Isolated BGRA and native BGRx probes both averaged
  ~35 samples/s including startup/idle, typically 38–40 during motion. Removing
  conversion did not solve it. Scraper/resolution restored; tunnel/server closed.
  No platform/GPU/disk/production capture mutation. Do not integrate this source
  as a claimed 50+ FPS fix; remaining attribution is GNOME compositor capture /
  readback / scheduling, not conclusively one of those components.
  Follow-up full-screen RecordArea is materially better: active 1200p bins
  53–58 source samples/sec, whole interval 49.37 including startup/idle. GNOME
  CPU ~45.5% of one core. Earlier RecordMonitor result is NOT a proven source
  ceiling. Small crop rate is confounded by damage leaving the region (source
  code confirmed). Source proof only: no >=50 Android acceptance yet.
  Next single A/B: full-area Mutter -> bounded latest-frame queue -> WAVF/LZ4 ->
  existing 4052/Android, preserving original RFB/input. Evidence/report retained;
  user session returned, scraper/resolution restored, no restart or Git upload.
- No commit or upload until explicitly authorized after license preparation.

### Current checkpoint — full-frame requirement / 2026-10-01

- Storage follow-up: removed 13 explicitly enumerated superseded/failed private
  frame-bridge test images (P8/P9/P10/P11/P25/P26/P27/P29/P32/P34/P35/gfxstream),
  reclaiming ~50 GiB. Retained P7 reference, clean-P9-on-P7, P33, working VirGL
  runtime, installed persistent disk, ESP backups, all official ISO and Windows
  files. Deleted tablet copies are not recoverable from tablet trash.
  Candidate APK FE3BA62B...F87978FE now installed successfully; installed Ubuntu
  launch started from the existing workspace UI. Native parity/runtime pending.

- Target clarified: 40–50 sustained complete 1920x1200 frame updates/sec;
  high dirty-region FPS alone is not acceptance. Keep the GOOD fallback.
- Bounded full-area Mutter -> LZ4 keyframe -> existing WAVF/4052 proof runs
  completed. BGRA path source/send ~25–34 during motion. Native BGRx path
  source ~46–53 in early active bins, later ~41; send ~24–34 with queue=1.
  Native full-frame copy/alpha ~5 ms, encode ~11–15 ms, socket write ~13–16 ms.
  Source-only ~55 FPS did not carry unchanged into the complete pipeline.
- Repeated APK reconnects were opening multiple receiver/guest bridge instances:
  shared presentation counters/report became confounded (including NUL gaps).
  Do not claim these reports prove exact Android presented FPS or >=40.
- Prepared an additive APK fix: generation-scoped single active frame socket,
  stale receiver shutdown, decode/feed timing, and optional bounded ARM64 native
  LZ4 decoder with Java fallback. Native enables only after valid overlap vectors
  and 2000 malformed/random parity checks run on the device. Host decoder smoke
  and 1080p/high-entropy tests PASS; native compilation/signature verify PASS.
  Device native parity/performance NOT YET TESTED.
- Candidate: `D:\UAVF-builds\display-lz4-20261001\apk-native-fullframe\WinAVF-test.apk`,
  SHA `FE3BA62BAB9B95C8C9A1C87FD5162A5D952DB101ED789CE73DDCFDD9F87978FE`.
  NOT installed: Android explicitly rejected it with
  `Requested internal only, but not enough space`; /data has ~662 MiB free.
  Installed APK remains the previous `E0839736...F8E38B1B8` build.
- Ubuntu was cleanly powered off: unmount/shutdown targets and `reboot: Power down`
  confirmed. User disk/ISO/firmware untouched. Bounded override self-removed and
  original scraper/capture restored before shutdown. Diagnostic sources retained.
- Next: free several GiB without touching installed/GOLDEN images, install this
  APK, boot the existing installed workspace (not reinstall), confirm native
  parity marker and single receiver, then ONE matched full-frame capture run.
  Do not start another polling/dirty-drawable series or claim full-frame target met.

## Active display recovery — 2026-09-30

- Read-only identity audit: APK installed at 16:23:40 still embeds prefix `BCC38A1E...B67C6E` / initrd `4D64609F...B32E1B`, not current Cline runtime sources. Fresh Live serial contains `DISPLAY_SOURCE=UAVF_SESSION_X1`, `XVNC_START DISPLAY=:1`, and `SESSION_DISCOVERY=XVNC_GNOME_SESSION`; zero packet throughput follows. Therefore this run never tested the intended GDM scraper chain.
- Required production contract: one real GDM/PAM/logind/systemd-user GNOME session, existing-display TigerVNC scraper, localhost 5901, existing RFB/WAVF/vsock 4052/Android. Never restore the second Xvnc GNOME session.
- Candidate replaces runtime entries only in the existing product initrd. Early CPIO, GPT/pre-ESP, kernel and EFI launcher remain unchanged. Prefix `30696E8F...8D04F7`, initrd `38D73206...0F17F9`; full artifacts in `D:\UAVF-builds\gdm-display-recovery-20260930`.
- Build now rejects embedded runtime/source mismatch. Live hook starts an existing-display scraper, not a new X server. GDM Xorg matching accepts its exact Xauthority argument as well as an explicit display argument (GDM can use `-displayfd`).
- [ ] One fresh runtime: prove session identity, scraper startup, RFB updates, WAVF/4052 and non-black Android frames. Do not claim display PASS from build checks.
- First candidate runtime: session discovery PASS at UID 1000 / DISPLAY :0 / XAUTHORITY `/run/user/1000/gdm/Xauthority`, user bus `/run/user/1000/bus`; scraper reports `GNOME_SHELL_COUNT=1`. RFB existing-display handshake at 1280x800 and one non-black Android frame pass. Stream then stalls; this is not a completed display acceptance test.
- Second defect isolated in the unchanged RFB client: ServerFence Request payloads were discarded. TigerVNC 1.13.1 uses their replies for congestion control. Offline server fixture requiring a pong fails before the correction and passes after it. Reply format and echo now match upstream TigerVNC; WAVF remains unchanged.
- Final candidate prefix `20B07030...3026660`, ESP `A4BD5599...70301BD`, initrd `A2068DD4...DCCD32C`. Next runtime must show `RFB_FENCE_REPLY=PASS` plus continuing non-black Android frames, not merely the initial frame. Evidence and both candidates are retained in the recovery directory.
- [ ] Only after display PASS: Snap Firefox and lock/unlock acceptance. No FPS/GPU/storage/installer redesign in this recovery.

## Release direction

- Work toward a usable release, not runtime-repair iterations for their own sake.
- Current order: prepare and user-test automated installation → update UI against the Figma prototype → user-test UI → release hardening.
- Disposable install cycles may run autonomously within the approved test disk; user acceptance is still required before release.
- No commit, GitHub publication, or release until the license decision is settled.

## Proven product baseline

- Generic Ubuntu ARM64 has reached GNOME on the device. The proven P7 platform contract and official Ubuntu Desktop ARM64 ISO remain unchanged.
- One virtual disk contains vda1 U-AVF ESP, vda2 official Ubuntu ISO, and vda3 dedicated Ubuntu root. Automatic install, late runtime staging, poweroff, and boot from persistent vda3 have now succeeded together. GOLDEN, official ISO, Windows baseline, and P7 platform contract remain untouched.
- The app-owned display/input bridge on 4052, Live readiness on 4051, VirGL/Xvnc graphics, network, and Live PCM audio each worked in prior runs. Installed login/session stability and installed audio still need validation.
- A previous installed login accepted the correct password and returned to GDM; this is a session-start/exit failure, not a wrong-password diagnosis. Do not reset credentials without new evidence.
- Production display remains the installed GNOME/Xvnc RFB incremental path. Keep direct XDamage/XComposite work as isolated R&D only; do not make it the normal workspace source.

## Completed milestone: installation pipeline

- [x] Add a fail-closed preflight for GPT, exact disk/partition sizes and start sectors, labels, and ESP/ISO filesystems.
- [x] Add Subiquity autoinstall config with the existing GPT/vda1/vda2 preserved and only vda3 formatted; request locale, keyboard, and account in the UI.
- [x] Move runtime staging to Subiquity `late-commands`, after successful install, and power off the Live environment after completion.
- [x] Keep staging idempotent/versioned; do not write `installed.ready` until GRUB/runtime validation succeeds.
- [x] Build a P40-derived platform prefix with that preflight while preserving the EFI launcher, kernel, GPT, and ISO. Candidate prefix SHA-256: `569FD4E462EC1788A374473B1E7DD9EF7378072C891EA5AD980599F6F4793062`; initrd SHA-256: `C254EC9E71AC9A81A91F62E2C04EEA0E8CBCDC43ECA0D55B84D799A0F02C935E`.
- [x] Add an explicit Reinstall action. It warns about vda3 data loss, backs up/verifies the ESP, and updates only vda1 before the installer runs.
- [x] Reduce APK asset packaging to user-facing install/live assets. Separate build: `out/release-install-geometry-20260928/WinAVF-test.apk`, SHA-256 `1B39E1D014B992EB9D8A0BC67268E5F4658848D884A1CC570A8B0CF1E54D0544`, 269,411,452 bytes. APK compile/sign/verify and embedded product-asset hashes pass; diagnostic renderer A/B images are not included.
- [x] Offline checks pass: autoinstall safety audit, source-script syntax, initrd archive/extracted-tree audit, preserved early CPIO, and unchanged platform launcher/kernel.
- [x] Fix Subiquity storage conversion by marking the preserved vda1 ESP as `grub_device: true`; integer byte offsets, contiguous partition geometry, and the fail-closed vda3-only filesystem action pass the static audit.
- [x] Fix late-command audio staging: durable Live-root fallback now supplies bridge, pactl, and parec when `/run` is unavailable. Full install proceeded through curtin, staged runtime, shut down Live, and booted persistent Ubuntu; fresh serial contains `UAVF_FIRSTBOOT=RUNTIME_ACTIVE` and `UAVF_AUDIO_RUNTIME=installed`.
- [x] Identify installed-display failure from fresh serial: no login session created `/run/user/1000`; the isolated Xvnc unit waited 60 seconds, exited, and restarted. Frame channel stayed at 0 FPS because its local Xvnc endpoint was not available. Evidence and screenshots are saved under `build-logs/install-audio-stage-fallback-20260928/`.
- [x] Implement runtime v4 to configure GDM X11 plus automatic local login for the dedicated `uavf` account before first boot. Bump staged/installed markers to v4 so the fix is applied once and readiness can't report the old runtime as current.
- [x] Offline validation for v4: shell syntax, autoinstall safety/schema audit, initrd CPIO preservation, and ESP replacement checks pass. Candidate initrd SHA-256: `B006B0D3821C705BEA580276EA5D2C22A2DA47745780FA86C0F635149C796706`; prefix SHA-256: `2C1CF7323018A3DC1337BC444A0EBDCD48C76AD04329693C5CA7A471A28486B2`; ESP range SHA-256: `48ABFE46861C2CFD72D339203611BE6F15921F1DFB073053AE791C1A71660439`.
- [x] Build and install v4 candidate APK, SHA-256 `9B62988465B894D4898367B3331C24515006407F1D003090206DB10F30508A07`, 269,411,452 bytes. It is signed/verified and staged for the next disposable vda3-only reinstall.
- [x] User-confirmed v4 install cycle completed; after pressing Reboot Now, the app automatically launched the installed Ubuntu workspace rather than returning to Live ISO. User reports the installed system is working. Capture a fresh report/log bundle during the next normal session to independently verify display, audio, input, network, and runtime markers; do not reinstall just for this.
- [x] User confirms the complete install cycle passed and the app automatically opened installed Ubuntu after reboot. Install/repair now routes to the persistent installation.
- [ ] During UI acceptance, verify stop/relaunch persistence and capture fresh installed runtime logs without reinstalling.

Test instructions and expected serial markers: [INSTALL_TEST_RUNBOOK_2026-09-28.md](INSTALL_TEST_RUNBOOK_2026-09-28.md).

## Current milestone: UI refresh and user acceptance

- [x] Inspect the Figma prototype and connected states using Figma MCP and map screens to working capabilities. See [UI_PROTOTYPE_MAPPING_2026-09-28.md](UI_PROTOTYPE_MAPPING_2026-09-28.md).
- [x] Implement truthful onboarding, compatibility, dashboard, workspace create/install/start/stop/menu/delete, settings, diagnostics, and recovery/error states in the app.
- [x] Remove actionable-looking fake controls for unsupported workspace tuning, gestures, multi-workspace support, telemetry, and update settings.
- [x] Add device preflight, technical log access, and diagnostics export backed by real app data.
- [x] Add relative pointer capture/release and the `Ctrl+Alt+Shift+Esc` runtime-controls shortcut; document unsupported gestures honestly.
- [x] Build/sign/verify UI candidate APK in a separate output directory: `android-app/out/ui-redesign-20260928/WinAVF-test.apk`, SHA-256 `0003A2F192CBC7F06A385F3B982AB54CCACBAEBAC6EB32A048CC0CD3C3B30C2F`. Host-side frame-decoder smoke and high-resolution tests pass.
- [ ] User-accept the refreshed UI and primary workspace flows on the tablet. The UI candidate was installed; active VM/runtime behavior still needs device acceptance.

## Performance follow-up: Full HD 40+ FPS, then 60 FPS

- [x] Record the user's installed-system baseline: desktop feels approximately 20 FPS; profile is already 1920×1080.
- [x] Identify a measurable cross-pipeline target: guest RFB capture/packet rate and Android decoded/prepared/drawn rate must be measured together under continuous motion.
- [x] Optimize WAVF receive parsing to avoid repeated copies of a growing partial frame; remove per-delta full-frame clone and update only dirty Bitmap rectangles for small deltas.
- [x] Disable routine full-frame raw diagnostic archive writes in the normal display path; leave prior user data untouched.
- [x] Raise the guest source capture ceiling to 60 FPS, bounded to 30–60, and avoid reconstructing the 1080p keyframe buffer on every incremental RFB update.
- [x] Host parser smoke/high-resolution fragmented-packet tests pass; guest Python syntax check passes.
- [x] Build/sign/verify separate FPS candidate APK: `android-app/out/fps-40plus-20260928-r3/WinAVF-test.apk`, SHA-256 `EFFCEB56D9737168114F2A98F7A5B697B68A769A0CD943AA14EB1BDD79A53249`. Not installed while the device VM is active.
- [ ] Install the separately built performance APK only when doing so will not interrupt an active VM; confirm display colors and UI controls.
- [ ] Provide the updated guest bridge to the already installed Ubuntu without reinstalling or formatting its persistent root disk. Fresh-install payload alone is not sufficient for the current workspace.
- [ ] Run one controlled moving-window test and correlate guest packet FPS with Android decoded/prepared/drawn FPS for at least three 10-second intervals.
- [ ] Achieve stable 40+ genuinely updated and presented FPS at 1920×1080 before trying 60 FPS. Do not increase resolution until this passes.

Status update 2026-09-29: stop FPS iteration for now. The direct WAVF/vsock 4052/Android dirty-region pipeline demonstrated about 96 FPS on a small changing drawable, but the actual GNOME XDamage sources tested (root/window tree and XComposite overlay) did not produce useful damage updates. Keep the known RFB incremental production baseline. Revisit 60 FPS as a separate task focused on choosing a production capture architecture, not more XDamage polling or diagnostic prefixes. Full evidence is in [FRAME_RATE_40PLUS_60_TARGET_2026-09-28.md](FRAME_RATE_40PLUS_60_TARGET_2026-09-28.md).

## Installed product checks — 2026-09-29

- [x] One normal launch of the existing persistent workspace reached the GNOME Overview/desktop; no reinstall or persistent-disk rewrite was done. Fresh runtime report says `PROFILE=UBUNTU_PERSISTENT_BOOT`, `DISK_GPT_AUDIT=PASS`, `VM_LAUNCH=PASS`.
- [x] GDM/login-loop blocker did not recur on that boot: `gdm.service` and `systemd-logind.service` started, GNOME Shell registered with GDM, and the desktop reached the app. This verifies the v4 automatic-login workaround and a usable user session; it does not verify password-based manual login. Do not reset the user's account/password.
- [x] Snap path started: `snapd.service`, `snapd.socket`, seeded service, and several snap mounts are present in the fresh serial. A GUI snap launch itself has not yet been acceptance-tested.
- [x] Guest pointer/touch input was accepted by the 4052 bridge (`INPUT_EVENT kind=1/2 accepted=1`) and changed GNOME from Overview to desktop.
- [x] Installed audio bridge connected on 4053 and emitted PCM S16LE 48 kHz stereo at about 192 kB/s with zero reported underruns. This proves PCM transport, not physical speaker audibility; final audible confirmation remains open.
- [ ] Capture a concise installed-system report on the next user session to validate guest logind session scope/runtime-dir, Snap application launch, network, and human-perceived audio without reinstalling.
- [ ] Keep installation pipeline release validation open for a second disposable clean cycle; do not erase or reinstall the current persistent workspace for this check.

### Additional user-session and UI audit — 2026-09-29

- [x] Locked the running installed GNOME session using its system menu. The lock screen rendered correctly.
- [x] Entered the user-provided `uavf` password through the guest input path (four masked characters were visibly entered). After Enter, the field cleared but the same lock screen remained; no desktop return was seen within 10 seconds. This reproduces the unlock/session-return symptom, but does not by itself distinguish PAM rejection from a post-auth session/resume failure. Do not reset the account password.
- [x] Launched the GNOME “Web browser” app from Overview. A browser window opened without an “Oh no” screen; `snapd.service` and the `snap-firefox` mount are present in this boot. Browser package identity/process and broader Snap app coverage remain to be verified.
- [x] Fixed pointer restoration after the runtime drawer closes (conditional on prior capture); candidate APK build passed. Needs tablet acceptance.
- [x] Added persistent Dark / Standard AVF appearance switching, product wallpaper, and light-theme contrast; candidate APK build passed. Needs tablet acceptance.
- [x] Built and signature-verified updated UI APK: `D:\UAVF-builds\ui-session-theme-20260929-r2\WinAVF-test.apk`, SHA-256 `347392549693322F5C86596EE7641259D02C5BD1B7C5D56EEDAAFF1AF38A5BD6`. Not installed because the VM was active at the lock screen.
- [x] Confirmed the app currently has one fixed persistent disk and one persistent VM name. The dashboard truthfully explains that extra independent workspaces are not yet supported; implementing them requires a per-workspace disk/installed-marker/selection model, not a cosmetic button.
- [ ] Reproduce the post-lock symptom with GDM/PAM evidence and fix it in the installed-runtime bootstrap without removing the required first-session logind setup. Validate the fix on a disposable install, not by resetting the current workspace.
- [ ] The current Figma MCP file resolves to a single page named `05 Archive / Old — Login`; requested `03 Screens & Prototype` and node `74:10` are not present in the live metadata. Obtain the intended current prototype or repair the Figma reference before claiming full prototype coverage.
- [ ] Implement a real multi-workspace data model before exposing “New workspace” when a persistent workspace already exists. Until then, preserve the single-workspace limitation visibly and do not route the action into destructive reinstall.

### Reinstall display regression — 2026-09-29

- [x] Current reinstall run is a new Live Casper boot, confirmed by fresh install report and serial markers; it is not the previous installed-session image.
- [x] Root cause of the stale-picture symptom: the Android bridge discards an all-black initial frame, while `FrameSurfaceView` retained the prior bitmap across VM transitions. Added frame-surface clearing at VM start/stop/error; candidate APK SHA-256 `2E28C20252E2B3AD05F5BE455546FE593117BCF0A21CCB311194F837FD70AD8B` was installed at 19:25 without clearing app data. Screenshot after update is black rather than the previous session, confirming the stale bitmap is gone.
- [x] Current Live installer is healthy and interactive at Subiquity's locale step (`ApplicationState.WAITING`, interactive sections locale/keyboard/identity; autostart request sent). Current frame report remains `frameCount=1`, `nonBlackFrameCount=0`, `decoded_fps=0.09`, `prepared_fps=0.00`, `drawn_fps=0.00`; guest capture waits about 8 seconds per request and sends zero packets.
- [ ] Fix the still-broken guest display stream before asking the user to interact with Setup. Live starts a private Xvnc `:1` plus `gnome-session`, while GDM/Xorg `:0` also starts; compare the actual Subiquity frontend display with RFB source and repair the install-profile capture path. Do not restart the active installation merely to clear the display.

Fresh evidence is saved under `build-logs/xdamage-120/product-installed-*`; display capture stayed on `XVNC_RFB_INCREMENTAL`. The tablet was left in the persistent Ubuntu session. The installed APK is still a development build containing the isolated direct-display prototype assets; do not call it a release candidate.

Details and current evidence: [FRAME_RATE_40PLUS_60_TARGET_2026-09-28.md](FRAME_RATE_40PLUS_60_TARGET_2026-09-28.md).

## Release hardening

- [ ] Complete two clean disposable install cycles and verify persistence across stop/relaunch without erasing vda3.
- [ ] Verify installed GNOME login/session, VirGL renderer, dynamic and static display behavior, input, network, and installed audio/latency.
- [ ] Test shutdown/restart/force-stop/relaunch, multiple workspaces, aborted setup, corrupt/missing ISO, missing storage, and recovery paths.
- [ ] Retain useful diagnostics/export; remove internal debug-only controls and assets from the distributable APK.
- [ ] Reassess APK asset download/packaging size, privacy/security, signing, permissions, and license; produce a release candidate only after acceptance tests.
- [ ] Prepare concise public release notes: working, limited, experimental, known issues, and remaining requirements.

## Guardrails and current caveats

- User confirmed that the latest complete installation flow rebooted directly into installed Ubuntu and is working. Do not reinstall or disturb the known-good workspace for UI development.
- Reinstall may format only the dedicated Ubuntu root partition vda3. Preserve GOLDEN, the official ISO, Windows baseline, and the proven P7 platform contract.
- The app requests installer fullscreen but AVF does not expose a guest-window acknowledgement.
- The autoinstall identity section is interactive; it creates the fixed local account `uavf`. Automatic local GDM login is currently a product behavior for this isolated workspace and needs a security/product review before public release; replace the temporary example password hash with per-install credentials before release.
- UI code has been refreshed but the candidate APK has not yet been accepted on-device. Tablet layouts, pointer capture, delete flow, and diagnostics export still need user/device acceptance.
- Keep all existing uncommitted repository changes; do not commit or publish.

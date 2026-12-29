# Heaven 4.0 on the Tab S11, driver 31.0.179.6

The Windows Vulkan ICD now waits for a new submit acknowledgement when a
second submit starts between the first acknowledgement and the waiter
reacquiring the lock. All retries share the original 96 ms budget. Device
identity, issue, journal and timeline checks still gate publication. The
miniport, relay, DXVK, Android server and display settings are unchanged.

## What triggered the change

The 179.5 diagnostic run recorded nine early wakeups in 158 QA76_JOIN events.
The waiter saw a successful event with another submit in flight. Leaving the
exact publication path at this point forced a full read of mapped memory.
One QA1391_WAITWIN window had 59 exact completions in 60 calls, gate=1 and
sk=24576. QA62_WIRE recorded six reads totalling 24 MiB in 294 ms.

In the 179.6 run, two of the last 160 joins completed after a second wait
(tag 5, 4.82 and 6.95 ms). The other 158 completed directly. The last 65
QA1391_WAITWIN windows had 4,770 exact completions in 4,770 calls and sk=0.
Some reads still occur outside that path. The main thread recorded four
reads totalling 16 MiB in 143 ms over a 93.7 s QA62_WIRE window.

## A frame on 179.5

The interval between SurfaceControl presents 9643 and 9644 measured 91.73 ms
(11640063474769 to 11640155208616 ns). Both had fence_signaled=1. The table
uses milliseconds after 17:14:10 on the Android clock. Guest slow-call times
were aligned to host submissions and semaphore waits by fitting a +18.5 ms
offset. Guest to host matches are approximate. Timeline semaphore values
identify host submissions and waits, but SurfaceControl does not carry
the DXVK submission ID.

| Guest operation | Guest interval (ms) | Android observation (ms) |
| --- | ---: | --- |
| Submit2 on thread 6384 | 4.3–9.5 | Signal 428, two command buffers, driver call 0.35 near 8.4 |
| Submit2 | 32.4–37.5 | Signal 429, one buffer, driver call 0.19 near 36.8 |
| Wait on thread 7680 | 39.1–65.5 | Wait for 429 ran for 23, ending at 63 |
| Fence status on thread 9828 | 41.2–45.5 | Concurrent with the wait |
| Submit2 | 41.4–46.5 | Signal 430, one buffer, driver call 0.12 near 46.1 |
| AHB queue submit on thread 9828 | 47.5–49.5 | SurfaceControl 9644 latched 1.54 ms after submission and presented 58.96 ms after submission |
| Wait on thread 7680 | 66.0–128.5 | Wait for 430 ran for 32, ending at 99 |
| Query results on thread 9828 | 73.1–91.5 | Concurrent with the wait for 430 |

The second wait extends past the displayed frame. Adding the submit, wait
and query durations would count overlapping work multiple times. The
wait for 430 also has about 30 ms outside the host wait. The trace cannot
assign that time to a particular scheduler, relay or transport call.

Across 10 s starting at 17:14:06.3, the median host Vulkan submit took
0.19 ms (277 reconstructed submits, p95 0.75 ms). The 208 logged host
semaphore waits of at least 4 ms had a median of 19 ms. The host already
accounts for substantial waits. There was no evidence for attributing each
wait to a Windows 15.625 ms sleep.

In one guest QA70 window of 88 Submit2 calls at 13 MHz, each averaged
8.01 ms including 1.46 ms before send, 0.010 ms in the client send and
6.54 ms until reply. This last number includes queueing, relay, vsock,
server work and return. The counters cannot separate socket syscalls,
bytes, replay time or Prism CPU time. The three submits in the example
overlap completion on another thread. Removing their acknowledgements
would not save their entire elapsed time. The ICD retains backpressure.

The Android GPU busy counter averaged 41.9% across 34 samples during this
instrumented interval. GPU timestamps in the two 5 s blocks summed to 651
and 616 ms/s. Timestamp profiling changes pass overlap. In the first 46
frames, 960×600 passes averaged 19.6 ms per frame, 4096² depth 15.9 ms,
full-size HDR 15.7 ms and the three-target pass 6.1 ms. These are profiled
costs, not an uninstrumented hardware limit.

## Comparison

Same Heaven command, engine configuration, DX11 fullscreen 1920×1200 and
DXVK tilerMode=False. The launch uses the existing quality preset and does
not force a quality override. The baseline is the archived 84affd3 launch.
Both runs use distinct physical present timestamps. The 1% low is the
reciprocal of the mean of the slowest 1% of intervals, rounded up in count.
Time windows start at swapchain creation. Loading took longer in the new
run, so the common warmed window starts at 70 s.

| Driver | Seconds | Presents | FPS | p50 / p95 / p99 (ms) | 1% low | Longest (ms) |
| --- | --- | ---: | ---: | --- | ---: | ---: |
| 179.5 | 60–177 | 1112 | 9.513 | 100 / 158.3 / 325 | 2.609 | 475 |
| 179.6 | 60–177 | 1390 | 12.391 | 75 / 116.7 / 216.7 | 2.968 | 991.7 |
| 179.5 | 70–177 | 1000 | 9.344 | 100 / 158.3 / 341.7 | 2.542 | 475 |
| 179.6 | 70–177 | 1354 | 12.655 | 75 / 116.6 / 200 | 3.700 | 358.3 |
| 179.6 | 60–191 | 1532 | 12.135 | 75 / 116.7 / 216.7 | 2.080 | 2750 |

At 17:33:56.773–17:33:59.523 a 2.75 s pause occurred beyond the baseline
capture. Android logged two pipeline compilations of 99.5 and 79.1 ms.
Neither the compiles nor the main thread's 384 ms of RPCs in the enclosing
6.8 s window explain the full gap. The source of that pause is unresolved.

In the warmed window on 179.6 GPU busy averaged 57.5% over 296 samples.
The final three UMD intervals accepted 70 of 70 AHB frames without slot
contention or fallback. Interop flush took 2686 ms total (38.4 ms per
frame), lock 341 ms (4.9 ms), acquire 80 ms (1.1 ms). Flush includes work
on other threads. Compare these with the 75 ms median frame interval
before changing the queue depth. One run per version cannot isolate
changes in temperature, clock speeds or cache state.

No GROUP_ERROR_FATAL or LMKD termination of the QA VM or renderer occurred
in the 179.6 test. Android reclaimed background apps. A separate instrumented
179.5 launch did lose the QA app to memory pressure. This run does not
establish 1600p stability. Heaven reported FL 11_0 and tessellationShader=1.
Edge WebGL2 multidraw drew 46 frames in 5.06 s. Edge reported hardware
rasterization and WebGL without GPU flags.

To compare captures, keep the swapchain creation line and consecutive
SurfaceControl frame logs for one run per file. Select an interval inside
both recordings.

    python present-stats.py --start 70 --end 177 baseline.log candidate.log

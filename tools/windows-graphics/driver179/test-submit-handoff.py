"""Exercise the ICD join loop with deterministic ACK, resubmit and teardown races.

Run on the Windows build host with a native clang executable. The wait hook
controls the state seen when the waiter reacquires the lock. No GPU is needed.
"""
import argparse
from pathlib import Path
import subprocess
import tempfile


source = Path(__file__).with_name("queue179_3.c").read_text(encoding="utf-8")
start = source.index('static int q76_join(')
join = source[start:source.index('\n}', start) + 2]
fixture = r"""
#include <assert.h>
#include <stdbool.h>
#include <stdint.h>
#include <windows.h>
typedef struct {
  unsigned inflight;
  bool permanent_opaque;
  uint64_t unique, issue;
  HANDLE join76;
  int64_t cool76;
} vkb1390;
typedef vkb1390 vkb_device;
static SRWLOCK lk = SRWLOCK_INIT;
static vkb1390 device;
static vkb1390 *get(vkb_device *d) { return d; }
static int q1390_native_sync(vkb_device *d) { return 1; }
static int vkb_async_results(void) { return 0; }
enum mode { NORMAL, RESUBMIT, BUSY, DESTROY, UNKNOWN_SUBMIT, CHANGED_ISSUE, TIMEOUT };
static enum mode scenario;
static uint64_t q81_pending(vkb1390 *s) { return scenario == CHANGED_ISSUE ? s->issue : 0; }
static unsigned calls;
static int64_t clock_ms;
static BOOL counter(LARGE_INTEGER *t) { t->QuadPart = clock_ms; return TRUE; }
static BOOL frequency(LARGE_INTEGER *f) { f->QuadPart = 1000; return TRUE; }
static DWORD wait_ack(HANDLE event, DWORD budget) {
  assert(event == device.join76 && budget == 96 - clock_ms && budget > 0);
  assert(++calls <= 4);
  if (scenario == TIMEOUT) { clock_ms += budget; return WAIT_TIMEOUT; }
  AcquireSRWLockExclusive(&lk);
  clock_ms += budget < 32 ? budget : 32;
  device.inflight = 0;
  if (scenario == BUSY || ((scenario == RESUBMIT || scenario == CHANGED_ISSUE) && calls == 1)) {
    device.inflight = 1;
    device.issue++;
  }
  if (scenario == DESTROY) { device.unique++; device.join76 = NULL; }
  if (scenario == UNKNOWN_SUBMIT) device.permanent_opaque = true;
  ReleaseSRWLockExclusive(&lk);
  return WAIT_OBJECT_0;
}
#define QueryPerformanceCounter counter
#define QueryPerformanceFrequency frequency
#define WaitForSingleObject wait_ack
"""
tests = r"""
int main(void) {
  for (scenario = NORMAL; scenario <= TIMEOUT; scenario++) {
    calls = clock_ms = 0;
    device = (vkb1390){ .inflight = 1, .unique = 1, .issue = 1 };
    vkb1390 *state = &device;
    unsigned tag = 0;
    uint64_t us = 0;
    AcquireSRWLockExclusive(&lk);
    int ok = q76_join(&state, &device, &us, &tag);
    ReleaseSRWLockExclusive(&lk);
    assert(!device.join76);
    switch (scenario) {
      case NORMAL: assert(ok == 1 && tag == 1 && calls == 1); break;
      case RESUBMIT: assert(ok == 1 && tag == 5 && us == 64000 && calls == 2); break;
      case BUSY: assert(!ok && tag == 2 && us == 96000 && calls == 3); break;
      case DESTROY: assert(ok == -1 && !state); break;
      case UNKNOWN_SUBMIT: assert(!ok && tag == 3 && calls == 1); break;
      case CHANGED_ISSUE: assert(!ok && tag == 19 && calls == 2); break;
      case TIMEOUT: assert(!ok && tag == 2 && device.cool76 > clock_ms && calls == 1); break;
    }
  }
}
"""
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("compiler", type=Path)
args = parser.parse_args()
with tempfile.TemporaryDirectory() as work:
    path = Path(work) / "handoff.c"
    path.write_text(fixture + join + tests, encoding="utf-8")
    exe = path.with_suffix(".exe")
    subprocess.run([args.compiler, "-std=c11", "-O2", path, "-o", exe], check=True)
    subprocess.run([exe], check=True, timeout=10)
print("Submit handoff tests passed")

# Changes from upstream libadb-android

1. `AdbConnection.open()` sent OPEN and then called `stream.wait()` without checking whether the
   peer's OKAY had already arrived. On a fast network the OKAY (and its `notify()`) can land before
   the `wait()`, so the caller slept forever — WristLoad showed "0%" and never moved.
   Now it waits in a loop on `AdbStream.isOpenAcknowledged()` with a 15 s timeout.
2. `AdbStream` exposes `isOpenAcknowledged()`.
3. `AdbStream.read()`: when the peer sent its last data and closed right away (normal for
   `exec:` commands, e.g. "Success" after an install), the reader drained the data and then waited
   forever because the wait loop ignored `mPendingClose`. It now returns end-of-stream.

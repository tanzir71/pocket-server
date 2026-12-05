# M8: Website Functions (QuickJS-ng in an isolatedProcess)

## Overview

Website shares can include optional JavaScript handlers under `functions/` inside a release:

```js
export default {
  async fetch(request, env) {
    const row = env.DB.prepare("SELECT count(*) AS n FROM visits").first();
    return Response.json({ visits: row.n });
  }
};
```

## Security boundary

- JavaScript runs on **QuickJS-ng** (`libpsquickjs.so`, MIT license) inside `IsolatedFunctionService`, declared with `android:isolatedProcess="true"` and `android:exported="false"`.
- Inside an Android `isolatedProcess`, the OS assigns a separate UID with **no network permissions** and **no filesystem access** to app files or SAF folders.
- The QuickJS runtime is created without `quickjs-libc` (no `os`, `std`, or file modules).
- The only capability exposed to JS is `__ps_host_call(json)`, which crosses Binder IPC back to `FunctionHostBridge` in the main app process.

## Host APIs (`env`)

All host calls are scoped strictly to the requesting `shareId`:

- `env.DB`: per-share SQLite database (`filesDir/sites/<shareId>/site.db`), prepared statements only (`prepare(sql).bind(...).all() / first() / run()`), capped at **10 MB** per share.
- `env.KV`: per-share key-value store (`get(key)`, `put(key, value)`, `delete(key)`), capped at 64 KB per value.
- `env.FORMS`: read-only access to the share's saved form submissions (`list(limit)`).
- `env.notify(message)`: posts a notification on the `Messages` channel (capped at 3 calls per request).

## Resource limits

- **CPU limit:** 50 ms per request enforced both by QuickJS's native `JS_SetInterruptHandler` (`CLOCK_MONOTONIC` deadline) and by a wall-clock watchdog in `FunctionExecutor`.
- **Memory limit:** 64 MB per request enforced by `JS_SetMemoryLimit` plus a 512 KB JS stack limit.
- **Response cap:** 1 MB max response body.

## Routing

Files in `functions/` map to URL paths:

- `functions/api/hello.js` → `/api/hello`
- `functions/users/[id].js` → `/users/42` (passes `params.id = "42"`)
- `functions/api/[[path]].js` → `/api/a/b/c` (catch-all)

# Bundled code

The ADB client is copied in as source (no JitPack needed):

- `io/github/muntashirakon/adb/**` from [libadb-android](https://github.com/MuntashirAkon/libadb-android)
  (commit 5c2acd4), dual licensed GPL-3.0-or-later OR Apache-2.0; used here under Apache-2.0
  (`libadb-android-LICENSE-Apache-2.0.txt`). `PRNGFixes.java` left out (only needed below Android 4.4), and the
  `androidx.annotation` annotations stripped so the app needs no AndroidX.
- `io/github/muntashirakon/crypto/**` from [spake2-java](https://github.com/MuntashirAkon/spake2-java)
  (commit 39dc3b8, pure-Java module), LGPL-3.0 (`spake2-java-LICENSE.txt`). Unchanged.

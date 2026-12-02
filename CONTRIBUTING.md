# Contributing

Thanks for helping. AutoBridge runs while people drive, so changes are kept small and checked on a truck before release.

1. Build it as the [README](README.md#build-it-yourself) shows, and run the tests:
   `./gradlew :app:testDebugUnitTest :phone:testDebugUnitTest`.
2. Open a pull request against `main`. GitHub runs two checks on it: the unit tests with a compile, and a full build
   of the truck app. Code review bots (Codex, Cursor Bugbot) may leave comments too.
3. Rules that always apply:
   - Android Auto's driving restrictions stay on.
   - No passwords, keys, Wi-Fi names, BSSIDs, IP addresses or locations in code, tests, logs or screenshots.
   - The Sierra's screens don't change by accident when the Silverado/Cadillac look changes, or the other way round.
   - Anything a driver will notice goes in [CHANGELOG.md](CHANGELOG.md).

Security problems: please report them privately under the repository's **Security** tab, not in an issue.

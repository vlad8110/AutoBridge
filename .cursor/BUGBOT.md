# Review rules for AutoBridge

AutoBridge is wireless Android Auto for GM EVs on Android Automotive OS: a truck app (`app/`, Kotlin + C++ on aasdk)
and a phone relay (`phone/`). It runs while people drive, so flag anything that could distract, crash or leak.

Flag as a bug:
- Anything that turns off or fakes Android Auto's driving restrictions. The truck's real driving state must reach Android Auto.
- Secrets or personal data in code, tests or logs: keystore passwords, API keys, real Wi-Fi names, BSSIDs, IP addresses,
  pairing codes, locations or routes. Logs may name the hotspot, never its password.
- Data from the network (the hotspot, the phone, weather) used without limits: unbounded reads, missing timeouts,
  trusting an answer that isn't signed with the pairing code where the code exists.
- Work on the main thread that can block (network, files, the car service), or code that runs every frame without need.
- A change for the Silverado/Cadillac look (`Gm.kt`, `buildGm()`, `Settings.silverado()`) that changes the Sierra's
  screens, or the other way round. The Sierra is the daily driver and must stay exactly as it was unless the change says so.
- Settings toggles that stop saving or restoring, or a change to how the truck finds and connects to the phone that
  isn't covered by a test in `app/src/test`.

Don't flag: the plain, short wording in comments and on screen (it's on purpose), or GPL-3.0 headers.

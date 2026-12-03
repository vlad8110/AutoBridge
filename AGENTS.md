# Project guidance

## Truck-owned hotspot rule

Owner-confirmed on December 2, 2026:

- Each truck provides and owns its own Wi-Fi hotspot. The phone joins the hotspot belonging to the truck it is using.
- Two trucks do not pair through one shared hotspot in the supported setup.
- "One phone, several trucks" means separate pairings with separate truck-owned hotspots, used one truck at a time.
- Preserve this networking model. Do not change it, or propose changes based on two trucks sharing a hotspot, unless the owner explicitly changes this requirement.
- A phone-provided hotspot or a shared hotspot for several trucks is outside the supported setup.

## Update compatibility

- A normal app update must preserve existing truck pairings and saved hotspot details, including older installs with more than four pairing codes.
- Bound the Wi-Fi setup reply without automatically discarding existing pairing codes during an update.

## Repository attribution

- Use descriptive branch names without a tool prefix.
- Keep assistant or provider badges, promotional links, signatures and co-author trailers out of repository files, commits, pull requests, comments and workflow output.
- Before publishing, verify that the action uses the owner's authorized personal account. Keep work local if only a branded bot identity is available.
- Perform automated reviews locally; do not enable or trigger public branded bot reviews.

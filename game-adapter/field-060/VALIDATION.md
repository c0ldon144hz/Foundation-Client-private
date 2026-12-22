# Foundation 0.7.0 verification

The 0.7.0 release JAR matches the file loaded by Minecraft. SHA-256 is `81E9709D82FEAC04737167AD8D6C110C8D7EA93B05C4F4DD5AA02922D8736DBF`.

The final run passed 678 automated checks and 121 checks in a disposable Minecraft 1.21.11 Fabric world. The in-game harness exercised the nine categories through the settings callbacks. It verified chunk grouping, both scanners, a real totem pop and inventory refill, Hover Totem slot return, Silent placement, ANBS+ attack, a Classic Double Tap on separate crystals, and pausing after the test mob died. The test used a high-health husk and blast-resistant backstops to keep the second interaction within normal reach. Earlier open-field trials showed that knockback can interrupt the pair.

The account and Realms errors in the offline test log are expected. The test did not connect to multiplayer or target other players. It does not verify every possible terrain, timing or display combination. Use the current build and test commands in README.md.

## Earlier Foundation 0.6.0 verification

The supplied JAR has SHA-256 `BB9E1468E6430829F746DF72D7450A592581295CB6796A2AADD9FBF6385B41B0`. The original was tested in a new Fabric 1.21.11 world with Loader 0.19.3, Fabric API 0.141.3 and Java 21. Its settings callbacks reproduced two issues.

- Sensitivity advanced on either mouse button. The secondary button now cycles backward.
- Vanilla rules forced Strict aim on while the control silently changed the stored manual preference. Strict aim and Speed are now read-only in this mode. Both can be changed with Vanilla rules off.

The patch also guards Start during import, refreshes controls when loading changes, fits AutoBuild preview controls into narrower windows, and retains both font licenses outside Minecraft's resource namespace.

The in-game test enumerates settings in Base Finder, Structures, Amethyst, AutoBuild, Visuals, FreeCam and Display. It invokes the actual row callbacks, checks toggle reversibility, exercises number limits and swatches, and tests forward and reverse choices. It exercises both Vanilla rules states, placement controls, defaults, and the model, materials and box screens. The fixture checks camera travel through a solid wall with a stationary player, idle restoration, build controls, walking, placement confirmation, waterlogging, buckets, Survival inventory use and scanner detections.

Coverage is at the control and behavior level. The runner does not physically click every pixel or verify every visual combination. The test world is flat and offline. It does not test real multiplayer, multiplayer seed paste/clear, accuracy across naturally generated structures, or the native OS file dialog. The offline test identity cannot fetch account properties or Realms data.

To repeat, use Java 21 and Gradle 9.2.1. Run `gradle -p game-adapter/field-060 remapSmoke gameChecks` then `./scripts/test-060.ps1 -JdkPath 'C:\Program Files\Java\jdk-21.0.11'` from the workspace. Only distribute the regular remapped JAR. The smoke fixture is for disposable worlds.

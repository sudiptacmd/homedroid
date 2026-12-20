# Dock companion

An optional cat that lives beside the clock in Dock mode. It is drawn in code (no image files), works
with every clock face and redraws about ten times a second while Dock is on screen.

Turn it on in **Dock > Customize > Companion**. Choose a coat (calico, tabby, grey or black) and a name.

## What it does

| Situation | Pose |
| --- | --- |
| Happy | Sits, plays or lies around; re-picked every 15 minutes |
| Content | Lies around, sits, sometimes plays |
| Hunger below 30 | Hungry, beside an empty bowl |
| Server has items needing attention | Worried (only with "React to server status" on) |
| Night window, or low energy | Sleeps |
| Tap (Dock opened from the app) | Plays for a minute |
| Long-press (Dock opened from the app) | Eats a snack (10-minute cooldown) |

- Hunger, mood and energy change with real time: hunger by 1 point every 20 minutes, mood every 30, energy
  every 45. Plugging in the phone feeds the cat once per charge. A running server with nothing to fix slowly
  lifts the mood. Nothing runs while Dock is closed; the cat catches up (at most 3 days) when it opens.
- Nothing is ever lost: a neglected cat just sleeps and sulks, and any charge or tap wakes it.
- **Screen saver:** touching ends a screen saver, so there the cat is display-only. Taps and long-presses
  work only in the Dock opened from the app. A long-press anywhere else still opens Customize.
- **Night:** every colour turns into a red of the same brightness, like the clock.
- **Full color** off tints the cat with the dock's accent color. Dimming follows the dock's dimming.
- The cat stops animating while the screen is blank, and stands still if the system's animations are off.
- No network, no telemetry. The state (three numbers and some timestamps) is in the private `pet` preferences.

## Code

| File | Job |
| --- | --- |
| `PetCore.kt` | Needs, mood, pose choice, colour mapping, animation curves, saved format (pure, unit-tested) |
| `CatScene.kt`, `SvgPathCore.kt` | The cat's shapes as data and SVG path parsing (pure, unit-tested) |
| `CatArt.kt`, `PetView.kt` | Drawing on a Canvas, crossfade between poses |
| `PetPrefs.kt` | Settings and saved state |
| `DockScreen.kt`, `DockSettings.kt` | The pet's place beside the clock, touches, the Companion section |

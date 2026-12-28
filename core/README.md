# Core

What every feature module shares: the on/off switches and the Toolbelt settings page.

A module puts a `<feature>` entry in its own XML and has one [`Feature`](src/main/kotlin/nz/adjmunro/toolbelt/core/Feature.kt) object with the same ID. The [settings page](src/main/kotlin/nz/adjmunro/toolbelt/core/ToolbeltConfigurable.kt) shows a tick box for each entry it finds. [`ToolbeltSettings`](src/main/kotlin/nz/adjmunro/toolbelt/core/ToolbeltSettings.kt) stores only the features that are off, in `toolbelt.xml`, so a new feature starts on. Flipping a switch sends a [`FeatureToggleListener`](src/main/kotlin/nz/adjmunro/toolbelt/core/FeatureToggleListener.kt) event, and each module adds or removes what it shows without a restart. A coroutine can follow `Feature.enabled()` instead.

[CONTRIBUTING.md](../CONTRIBUTING.md) explains how to write a module.

[Back to Toolbelt](../README.md)

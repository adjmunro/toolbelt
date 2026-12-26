# Checked exceptions

Warns when Kotlin code calls something that throws a checked exception and neither catches nor declares it.

![A warning on a call to get(): Unhandled IOException from execute() in get(). The same call inside try and withContext has no warning](images/warning.png)

## What it does

Kotlin has no checked exceptions, so nothing reminds you that OkHttp's `execute()` throws `IOException`. This inspection does.

- "Checked" means what it does in Java: everything except `RuntimeException`, `Error` and their subclasses. A `CancellationException` is never reported.
- Private and local functions don't need `@Throws`. The warning goes to whoever calls them and names the source, as in the picture.
- It follows exceptions through lambdas. In the picture, `withContext` runs its lambda on the spot, so the `catch` around it counts.

⌥⏎ on a warning has the fixes. You can add `@Throws`, surround the call with `try`/`catch`, add a `catch` to the `try` that is already there, or ignore that exception in the project.

![The fixes for the warning, with "Add @Throws(IOException::class)" first](images/fixes.png)

If it misjudges a function's lambda, a fix records what the function does with it, in `.callthough.throws` or `.ignore.throws` in the project's folder. Those are the names and format that the Csense plugin uses, so its files keep working.

## Using it

It is an inspection called "Unhandled checked exception", on by default, in Settings, Editor, Inspections, Toolbelt. `@Suppress("ToolbeltCheckedExceptions")` silences one place. There are no actions.

The options are in Settings, Tools, Toolbelt, Checked Exceptions.

| Setting | Default |
|---|---|
| Report unchecked exceptions | Never |
| Check test sources | Off |
| Ignored exceptions in this project | `java.lang.InterruptedException` |

If you used Csense, its choices for the first two are taken over the first time. The ignore list is in `.idea/toolbeltExceptions.xml`, so a team can share it.

## How it works

[`ThrowSites`](src/main/kotlin/nz/adjmunro/toolbelt/exceptions/ThrowSites.kt) finds every expression that can throw. That includes calls, `throw`, property reads, operators and `for` loops. [`DeclaredExceptions`](src/main/kotlin/nz/adjmunro/toolbelt/exceptions/DeclaredExceptions.kt) reads what a function declares from `@Throws` or Java's `throws`. For compiled Kotlin it reads the class file, because the annotation isn't kept there but the `throws` clause is.

[`ExceptionFlow`](src/main/kotlin/nz/adjmunro/toolbelt/exceptions/ExceptionFlow.kt) walks outwards from each place until something catches or declares the exception. At a lambda, [`LambdaRules`](src/main/kotlin/nz/adjmunro/toolbelt/exceptions/LambdaRules.kt) decides whether it runs on the spot. It looks at contracts, `inline`, functional interfaces and the source of your own functions.

It runs off the EDT with the IDE's other inspections. [The deep dive](../docs/exceptions-deep-dive.md) has the full rules and the reasons for them.

## Limits

- **`InterruptedException` is ignored by default**, because every `runBlocking` declares it. Take it off the list in the settings if you want it back.
- **It stays silent when in doubt.** For example, there is no warning for a lambda passed to a function that something overrides.
- `.kts` files are never checked.
- KDoc's `@throws` doesn't count, because it is only prose.

[Back to Toolbelt](../README.md)

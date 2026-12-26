# Type mismatch hints

Shows which part of a Kotlin type is wrong, at the end of the line with the error.

![Kotlin code with five type errors. Each line ends with a short hint, such as "List<needs StationId got String>" or "needs non-null String"](images/hints.png)

## What it does

The compiler's message gives both types in full, and you have to spot the difference. The hint shows only that difference:

- the type argument that differs, with its name, as in `Result<T: needs Station got StationDto>`. Collections go without the name
- `needs non-null String` when nullability is the whole problem
- the parameter or return type that differs in a function type
- the branch at fault when an `if`, `when`, `try` or `?:` mixes types

If a line has several errors, the hint names the expression before each one.

Rest the mouse on a hint to see both types in full.

![The tooltip below a hint, with the needed function type above the one it got](images/full-types.png)

## Using it

Hints appear by themselves. There are no actions. The options are in Settings, Tools, Toolbelt, Type Mismatch Hints.

| Setting | Default |
|---|---|
| Show hints when only the nullability differs | On |
| Name the type parameter that differs | On |
| Longest hint | 80 characters |

The colours are in Settings, Editor, Color Scheme, Type Mismatch Hints.

## How it works

The module doesn't check types itself. [`MismatchFinder`](src/main/kotlin/nz/adjmunro/toolbelt/mismatch/MismatchFinder.kt) reads the errors that the Kotlin compiler has just found for the IDE's own red underlines, with the two types attached. It runs right after the IDE's highlighting and off the EDT, when those errors are still in memory.

[`TypeDiff`](src/main/kotlin/nz/adjmunro/toolbelt/mismatch/TypeDiff.kt) then walks both types side by side and keeps the smallest parts that explain the error. It knows about variance. A `List<Int>` is fine where a `List<Number>` is needed, but a `MutableList<Int>` isn't. [`HintText`](src/main/kotlin/nz/adjmunro/toolbelt/mismatch/HintText.kt) turns the result into a line that fits, and leaves out matching parts as `…`.

## Limits

- Some errors have no pair of types to compare, and get no hint. Examples are a call on a nullable value without `?.`, and a call that fits none of several overloads.
- There are no hints when the file's highlighting is off or set to "Essential".

[Back to Toolbelt](../README.md)

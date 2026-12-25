# Checked exceptions deep dive

## Conclusion

Rebuild it, sharing no code. Most of Csense's false positives have one cause: it can't tell what a lambda does. It never reads contracts or the `inline` flag from compiled libraries, so it relies on a hand-kept list of function names. Any lambda that isn't on the list is treated as if no `try` or `@Throws` around it exists. That covers `withContext`, `coroutineScope`, `withLock`, most project helpers and every Java callback.

The Analysis API gives us both facts for library code, so most of the list goes. Ours differs in five ways:

1. **Lambdas are classified** from contracts, `inline`, functional interfaces and the source of project functions. If we still can't tell, we only warn when nothing around the lambda would have handled the exception.
2. **Checked means what Java means.** `RuntimeException`, `Error` and `CancellationException` are not reported.
3. **Private and local functions need no `@Throws`.** We work out what they throw and warn at the caller.
4. **Overrides may throw what the base method declares.**
5. **It also finds more.** Csense misses compiled Kotlin such as OkHttp's `Call.execute()`, and Java getters used as properties such as `connection.inputStream`.

**Evidence.** Findings about Csense come from reading its code, not running it. The design was corrected after the module was built against 262.10968.63, and everything from Design on describes what is there.

## How Csense works

Sources: plugin 3.0.2, [`8cdb71c`](https://github.com/csense-oss/idea-kotlin-checked-exceptions/tree/8cdb71c9b0f2a01a38930618e48cd5cf5fce23e8), the installed version. Its helper library is [idea-kotlin-shared-base](https://github.com/csense-oss/idea-kotlin-shared-base/tree/0cde3a8) at `0cde3a8`, the 0.2.1 merge (that version has no tag). Below, `V` is `visitors/IncrementalExceptionCheckerVisitor.kt`, and `B/` is the library's `src/main/kotlin/csense/idea/base/bll/`. Neither repo contained instructions aimed at an AI.

**Finding exceptions**

| Source | How | Where |
|---|---|---|
| `@Throws` | First matching annotation, class literals only. If none resolve, assumes `Throwable` | `B/kotlin/KtAnnotationEntry.kt:12-38` |
| Java `throws` | `PsiMethod.throwsList`. An unresolved class becomes `Throwable` | `B/psiWrapper/function/operations/ThrowsTypes.kt:18-27` |
| `throw` | Type of the expression, falling back to `Throwable` | `B/kotlin/KtThrowExpression.kt:9-23` |
| KDoc `@throws` | Text search, project sources only. Also counts as a declaration | `B/kotlin/KtAnnotated.kt:14-46`, `repo/KDocRepo.kt` |
| Bundled list | Small maps of stdlib functions, incomplete by its own comments. All unchecked types, so off by default | `builtin/throws/` |

There is no inference: a function without `@Throws` or KDoc is assumed not to throw. It runs in K2 mode, but mostly through PSI references (`mainReference.resolve()`). It opens an analysis session only for expression types (`B/kotlin/KtExpression.kt:65-75`). `csense-kotlin` supplies general collection and string helpers. `idea-kotlin-shared-base` does the resolving, type hierarchy, contracts and settings storage.

**Deciding it is handled**

- It carries a list of "captures" down the tree: catch types (`V:28-35`) and the function's own `@Throws` (`V:116-122`). Matching is by class name up the superclass chain (`B/psiWrapper/class/operations/is/IsSubTypeOfAny.kt:10-26`).
- Each lambda keeps the captures only if it is "call-through": on the bundled lists, has a contract in project source, is annotated `@RethrowsExceptions`, or is in `.callthough.throws` (`repo/CallThoughRepo.kt:18-23`). Otherwise the captures are thrown away (`V:210-216`, `bll/KtLambdaExpression.kt:8-26`).
- `runCatching` is the only built-in catch-all (`bll/ignore/IgnoreInMemory.kt:12`). `inline` is never consulted. Coroutine builders are commented out (`builtin/callthough/KotlinCallThough.kt:197-210`).
- Entry points are named functions and properties with accessors or delegates (`inspections/IncrementalCheckedExceptionInspection.kt:53-56`). Constructors, `init` and plain initialisers are never entry points. Delegates are entered and then skipped (`V:98-110`).

## False positives

In the order I'd expect an Android or KMP developer to hit them. The order is my judgement, supported by the issue tracker, where lambda handling (#2, #9, #22, #27, #33) and exception types (#5, #18, #25, #26, #35, #49, #51) dominate. `io()` is `@Throws(IOException::class)`. The lambda examples (F1 to F3, F10, F12) sit in a function that declares `IOException`, and are flagged anyway.

| # | Cause | Example it wrongly flags | Where |
|---|---|---|---|
| F1 | Compiled library contracts are not read, and `inline` is ignored | `try { withContext(IO) { io() } } catch (e: IOException) {}`. Same for `coroutineScope`, `withTimeout`, `runBlocking`, `lock.withLock` | `B/psiWrapper/function/operations/FindCallsInPlaceContracts.kt:20-23` |
| F2 | Project functions taking a lambda need a contract, an annotation or a dotfile entry, even when they catch (#2, #33) | `inline fun <T> timed(b: () -> T) = b()` then `timed { io() }` | `repo/CallThoughRepo.kt:18-23` |
| F3 | Lambdas passed to Java, or stored first, never match a Kotlin parameter | `executor.submit(Callable { io() })`, although `call()` declares `Exception` | `B/kotlin/KtLambdaExpression.kt:13-20` |
| F4 | An override's inherited `throws` is ignored (in the author's `todo.md`) | `override fun read(): Int = io()` on an `InputStream` | `V:116` |
| F5 | `Error` counts as checked | `throw AssertionError()`, `throw NotImplementedError()` | `B/psiWrapper/class/operations/is/IsSubtypeOfRuntimeException.kt:8-20` |
| F6 | Only the first resolvable supertype is followed, so an interface hides the real parent. Probably part of #49 | `class ApiError : Retryable, RuntimeException()` then `throw ApiError()` | `B/psiWrapper/class/operations/SuperClass.kt:16-21` |
| F7 | Generic `throws X` is taken literally | `optional.orElseThrow { IllegalStateException() }` | `ThrowsTypes.kt:24-26` |
| F8 | Unknown types become `Throwable`, which `catch (e: Exception)` doesn't cover | `try { throw t } catch (e: Exception) {}` where `t: T` and `T : Exception` | `KtThrowExpression.kt:9-16` |
| F9 | Method references are checked where they are written | `runCatching(::io)`, `val f = ::io` | `V:265-281` |
| F10 | List lookups keep one parameter per function name | `list.groupBy { io() }`: only `valueTransform` survives | `KotlinCallThough.kt:80-81`, `CallthoughInMemory.kt:97-98` |
| F11 | Property reads skip the "ignore runtime exceptions" setting, and catching one doesn't clear it because the catch *is* filtered | `@get:Throws(IllegalStateException::class) val token` | `V:188`, `V:30` |
| F12 | A labelled lambda isn't matched to its argument | `list.forEach loop@{ io() }` | `KtLambdaExpression.kt:18-20` |
| F13 | Private helpers must repeat `@Throws`. By design, but noisy | `private fun header() = io()` | no inference |

## False negatives

| # | Missed | Where |
|---|---|---|
| N1 | Compiled Kotlin with `@Throws`: OkHttp, Okio. The annotation has source retention, so only the bytecode `throws` survives (tested) | `KtAnnotated.kt:20-23` |
| N2 | Java getters and setters used as properties: `connection.inputStream` | `V:185`, only accepts `KtProperty` |
| N3 | `catch (e: IOException) { throw IOException() }`: the catch block counts as inside its own `try` | `V:32-37` |
| N4 | `val x get() = io()`: visiting starts below the root expression | `V:80` |
| N5 | Constructors, `init`, initialisers, `by lazy { }`, super constructor calls | entry points above |
| N6 | Operators, indexing, `for` iterators, destructuring, delegate `getValue` | no visitor |
| N7 | Property writes are checked against the getter | `V:188` |

Other quirks. Nested functions are visited twice, so they can be reported twice (`V:112-124`). The message prints a type's name only if it has a Kotlin type alias, so `IOException` comes out blank (`B/psiWrapper/class/operations/ColoredString.kt:20`). "Add @Throws" re-parses the whole function, which puts the annotation above the KDoc, and can't work on getters (`quickfixes/add/AddThrowsTypesQuickFix.kt:44-50`). "Add catch" can target a `try` outside a detached lambda, where it changes nothing (`V:214`).

## Performance problems

- Kotlin reflection (`KClass.functions`) on every class lookup by name: `wrapper/KotlinClassIndexWrapperStrategy.kt:153-193`.
- File system checks for each lambda that isn't on the built-in lists, under a read lock: `files/CachedFileInMemory.kt:86-88`.
- Contract search walks the callee's whole body and resolves every call in it, repeatedly per lambda, uncached: `FindCallsInPlaceContracts.kt:24-26`.
- Static maps hold projects and PSI for ever: `bll/ProjectClassResolutionInterface.kt:27`, `B/psiWrapper/class/operations/Resolve.kt:12`. This is the leak in #45 and a likely cause of the invalid PSI in #43.

It does not walk call graphs.

## Settings to carry over

| Csense | Format | Ours |
|---|---|---|
| `.callthough.throws` in the project root (their spelling) | One `fully.qualified.function parameterName` per line | Read as is: "runs in place" |
| `.ignore.throws` in the project root | Same | Read as is: "catches everything" |
| `@RethrowsExceptions`, `@CatchesExceptions` on a parameter, in `csense.kotlin.annotations.exceptions` or `org.csenseoss.kotlin.annotations.exceptions` | Annotation | Honoured |
| `@Suppress("CheckedExceptionsKotlin")` | Inspection ID | Honoured through `alternativeId` |
| `CsenseCheckedExceptionKotlinV2` + `ignoreRuntimeExceptions`, `ignoreTestExceptions`, `ignoreDeprecated` | Application `PropertiesComponent`, stored only when not the default (`true`) | First two read once on first use. The third is dropped |

This machine has no changed Csense settings, and I found neither dotfile directly under `~/Developer/*`. We keep the dotfiles as our own format: they can be committed, and Csense users need no migration.

## Design

### What is reported

A thrown type is reported if it is a `Throwable` and none of these:

- a subtype of `java.lang.RuntimeException`, `kotlin.RuntimeException`, `java.lang.Error` or `kotlin.Error`
- a `CancellationException` (`java.util.concurrent` or `kotlin.coroutines.cancellation`), whatever the settings say
- on the ignore list
- unresolvable. We stay quiet rather than guess `Throwable`

Unchecked types are a three-way setting: **never** (default), **when declared** with `@Throws` or `throws`, or **when declared or thrown**. `@Throws(IllegalStateException::class)` is common for Swift interop and says little to Kotlin callers, so it stays off.

KDoc `@throws` is not a source. It is prose, needs its own name resolution, and caused #49. A function documented but not annotated gets a warning in its body, and one fix adds the annotation.

### Where exceptions come from

| Code | Exceptions |
|---|---|
| Call, constructor, operator, index, `for`, destructuring, delegate, `super(...)` | Declared by the resolved function, plus inferred ones if it is private or local |
| Property read or write | The getter's or setter's, including Java's |
| `throw x` | Static type of `x`. For `a ?: b`, `if` and `when`, that of each branch. Quiet if it is only known as `Exception` or `Throwable`, unless it is constructed right there |
| `throw e` where `e` is the catch parameter | What the `try` block can throw into that clause, as Java does. `catch (t: Throwable) { close(); throw t }` then adds nothing new. Types that the code before the `throw` has ruled out are left out, below |
| `::io` passed as an argument | As if the argument were `{ io() }`. A stored reference throws nothing |

**Ruled out before a rethrow.** In a `catch (e: Exception)`, read the conditions on the way to `throw e` and ask each caught type whether it can still get there: `if`, `when` (with or without a subject), `&&`, `||`, `!`, `e as? X ?: throw e`, an earlier `return`, `throw`, `break` or call that never returns, and a local `val` holding `e` or a check on it. So `if (e is IOException) return; throw e` doesn't rethrow `IOException`. Anything else in a condition counts as unknown, and unknown still warns: after `if (e is FileNotFoundException) return`, an `IOException` is still possible. The same check decides what a project function lets through, and only the first matching `catch` counts.

The default value of a private function's parameter only counts for calls that leave the argument out.

"Declared" is the function's own `@Throws`, plus the Java `throws` clause, plus the `expect` declaration's for an `actual`. For a generic `throws X`, substitute the call's type argument, and ignore it if that is unknown. Multi-file facades such as `kotlin.io.path` and Okio's `File.source()` have no light methods, so their `throws` is read from the class file.

### Where they go

From the throwing expression, walk up:

1. **`try`**, if we are in the `try` block and a catch type is a supertype: handled. Catch and finally blocks are outside it.
2. **Lambda**: classify it (next section).
3. **Function or accessor**: handled if it, or anything it overrides, declares a supertype. Otherwise, if it is private or local with no `@Throws`, add the type to its inferred set. Otherwise report.
4. **`init`, member initialiser, super call**: handled if the primary constructor declares it, or with no primary constructor, if every secondary one that calls `super` does. Otherwise report.
5. **Top-level or `object` initialiser**: report.

### Lambdas

Resolve types first, because most calls throw nothing. Classify a lambda only when an exception reaches it. First match wins:

| Rule | Result |
|---|---|
| Callee doesn't resolve (half-written code, unsynced project) | Silent |
| Dotfile entry or Csense annotation | As stated |
| Bundled list, below | As stated |
| Passed to a non-inline `@Composable` | Detached |
| Project function with source | Read its body, below. Carry on down this table if that gives unknown |
| `callsInPlace` contract | In place |
| `inline` function, parameter neither `noinline` nor `crossinline` | In place |
| Functional interface, or its constructor such as `Callable { }` | Handled if the method declares it. Otherwise unknown |
| `val read = { io() }` in a function, only ever called directly | A local function: warn where it is called |
| Anything else, including other lambdas stored in a variable | Unknown |

The source comes before the contract and `inline`, because an inline function can still catch what its lambda throws. `execute(Runnable { io() })` follows the bundled rule for `execute`, as `execute { io() }` does.

- **In place**: carry on from the call.
- **Catches**: handled if the caught types cover it, else in place.
- **Detached**: nothing outside can catch it. Report.
- **Unknown**: carry on. If something outside handles it, stay quiet. Otherwise report at the lambda. This is the main trade: we miss a real problem rather than invent one. A private function around it counts as not handling it, and the type isn't added to its inferred set.

**Reading a project function.** A function that can be overridden, in an interface or an open class, is trusted until something in the project overrides it. Then there is no telling which version runs, so stay silent. The search costs about 0.4 ms after an edit with 400 implementing classes, and 1.4 s the first time in a cold IDE. Otherwise, find every use of the parameter in the body, and follow it outwards through `try` blocks and other lambdas, for at most 3 functions. An exception is handled if *every* use catches it. The rest go wherever all the uses agree: in place, detached (`fun task(b) = scope.launch { b() }`) or unknown. Coming back to a parameter we are already reading adds nothing new, which covers retries, tree walks and functions that call each other, wrapped in another lambda or not. A lambda that is never used never throws. This fixes #2 and #33 without annotations.

**Bundled list.** Kept only for behaviour no signature shows:

| Functions | Result |
|---|---|
| `kotlin.runCatching` (both), `Result.mapCatching`, `Result.recoverCatching`, `kotlin.test.assertFails`, `assertFailsWith`, JUnit `assertThrows` | Catches everything |
| `kotlinx.coroutines.suspendCancellableCoroutine`, `runInterruptible`, `withTimeoutOrNull`, `suspendCoroutine`, array constructors | In place |
| Stdlib functions that take a lambda without `inline` and call it on the spot: `forEachLine`, `forEachBlock`, `joinToString`, `chunked`, `windowed`, `removeAll`, `retainAll`, `binarySearch`, `replace` with a `Regex`, `sortBy` and `sortedBy`. Not their lazy versions on `Sequence` | In place |
| JDK members and their overrides: `Iterable.forEach`, `Iterator.forEachRemaining`, `Collection.removeIf`, `List.replaceAll`, `Map.forEach`, `compute`, `computeIfAbsent`, `computeIfPresent`, `merge`, `replaceAll`, and `Optional`'s. The Analysis API gives the collections their Kotlin names, such as `kotlin.collections.MutableMap.merge` | In place |
| `ExecutorService.submit`, `CompletableFuture.supplyAsync`, `runAsync` | Silent. The `Future` keeps it |
| `kotlinx.coroutines.launch` | Structured. On a scope of its own, silent if its context or the scope has a `CoroutineExceptionHandler`. Looks at the scope expression, and at a `val` in the same file that it names |
| `kotlinx.coroutines.async` | Structured, but silent in `supervisorScope` or on a stored scope, because `await()` rethrows it |
| `kotlin.concurrent.thread`, `java.lang.Thread` constructor, `Executor.execute` | Detached |
| Functions in `kotlinx.coroutines.flow` that return a `Flow` (`flow`, `map`, `onEach`) | Silent. The collector gets it, often through `.catch` |
| Other functions in that package (`collect`, `first`, `fold`) | In place |

**Structured**: if the builder's receiver is the implicit receiver of an enclosing `coroutineScope`, `withContext`, `withTimeout`, `withTimeoutOrNull`, `runBlocking`, `launch`, `async`, `channelFlow` or `callbackFlow` lambda, jump to that lambda and carry on from there. A `try` directly around `launch` is skipped, because it really doesn't catch. On `supervisorScope` or a stored scope such as `viewModelScope`, `launch` is detached.

### Inference

On for private and local functions and accessors without `@Throws`, and nothing else. All their callers are in the same file, so this never opens another file. It is transitive with no depth limit: start with empty sets, repeat over the file's private and local functions until none grows. Recursion is then safe. Each pass visits every place that throws, so functions declared before their callers need one pass and one more to confirm.

Public, internal and protected functions are not inferred. They get the warning in their own body, where the fix belongs. Inferring them as well would repeat one mistake at every caller.

### Caching

The inspection run is the unit of work, so there is no result cache. Times for the finished inspection on 300 generated functions in about 2,100 to 2,400 lines, in the test IDE:

| File | Cold | Warm | After an edit |
|---|---|---|---|
| Everything declared, first file in a cold IDE | 3.0 to 5.5 s | 70 to 100 ms | 180 to 210 ms |
| Nothing declared, 1,500 warnings with fixes | 1.5 s | 70 to 85 ms | 155 to 165 ms |
| 300 private functions in a chain | 0.8 s | 35 ms | 80 to 90 ms |
| 200 private functions in circles, 20 exceptions, 1,222 lines | 0.2 s | 70 to 80 ms | 165 to 190 ms |

Cold includes resolving the bodies, which highlighting has to do anyway, and the first row also includes loading the analysis classes and the jars.

| Cached | On | Invalidated by |
|---|---|---|
| Exceptions of a compiled Kotlin function, as `ClassId`s (2 to 48 ms on first use) | The decompiled declaration | `ProjectRootModificationTracker` |
| How a project function uses a lambda parameter | The `KtParameter` | `PsiModificationTracker`, since it depends on bodies, and the dotfiles |
| Whether a project function is overridden | The `KtNamedFunction` | `PsiModificationTracker` |
| Parsed dotfiles | The project | The files, plus `VFS_STRUCTURE_MODIFICATIONS` |

Use `CachedValuesManager`. Never cache a `KaType`, `KaSymbol` or `KaSession`. Override `runForWholeFile()` to return `true`, because an edit in a private helper changes warnings at its callers. Neither dotfile is source code, so a file listener rechecks the open editors when one changes.

### Special cases

- **Suppression**: the platform's `@Suppress` and `@file:Suppress`, with ID `ToolbeltCheckedExceptions` and alternative ID `CheckedExceptionsKotlin`. `//noinspection` has no effect on this inspection in Kotlin files. Suppressing a function's body doesn't change what callers see.
- **Test sources**: skipped by default, using `TestSourcesFilter`. `.kts` files are always skipped.
- **`main` and lifecycle methods**: reported. `main` can take `@Throws`. `onCreate` can't usefully, so it only gets the try/catch fix.
- **Overrides**: no `@Throws` fix. Callers through the base type wouldn't see it, and Kotlin/Native rejects it.
- **Compose**: the compiler forbids `try` around composable calls, so don't offer the fix if the statement contains one outside a nested lambda. Never offer `@Throws` on a composable.
- **Android**: types come from the module's own classpath, so platform classes with `throws` clauses need no special handling.
- **KMP**: `kotlin.Throws` is an alias of `kotlin.jvm.Throws` on the JVM and a real annotation elsewhere, so accept both IDs. Common code has no Java clauses, so only `@Throws` counts there. Insert plain `@Throws`, which needs no import.
- **`@Deprecated` with level `ERROR` or `HIDDEN`**: skip the body (#20).

### Inspection and fixes

One `LocalInspectionTool`, level Warning, on by default, not dumb-aware. It also runs from Inspect Code, which covers #39. Highlight the callee's name or the `throw` expression, not the whole call. One problem per expression, listing every type. Text: `Unhandled IOException`, or when inferred, `Unhandled IOException from read() in header()` for a call and `Unhandled IOException thrown in header()` for a `throw`. No gutter icons. When the feature is off, `buildVisitor` returns an empty visitor.

| Fix | Effect |
|---|---|
| **Add catch for X** | Only if a `try` encloses it before any lambda that isn't in place. Adds a clause after the last catch, before `finally`, unless a `catch` covers it by now |
| **Surround with try/catch** | Wraps the nearest whole statement in the innermost block. For `val x = io()` and `fun f() = io()` it wraps only the right-hand side, so `x` stays in scope. One catch per type, dropping subtypes of another. Body: `TODO("Handle IOException")`, selected |
| **Add @Throws to `f`** | Adds the annotation below any KDoc, or appends to the existing one, including the `exceptionClasses = [...]` form, `@get:Throws` on the property and an import alias. Leaves out what is declared by now, and keeps comments. Goes on the accessor for properties and on `constructor` for classes. Not offered inside a detached or unknown lambda. In a `suspend` function whose module targets Native, also adds `CancellationException::class`, which the compiler requires |
| **Lambda of `g` runs in place / handles exceptions** | Appends a line to the matching dotfile. Offered for detached and unknown lambdas |
| **Ignore X** | Adds the type to the ignore list |

The first three are `PsiUpdateModCommandQuickFix`, so they get previews. Inspect Code finds every problem first and then applies the fixes one by one, which is why they check again. Write fully qualified names, then shorten. The last two sort below the others.

### Settings page

Tools, Toolbelt, Checked Exceptions:

- Unchecked exceptions: never / when declared / when declared or thrown
- Check test sources (off)
- Ignored exceptions, one per line, stored per project in `.idea` so a team can share it. `a.b.C` covers C and its subtypes, except that `java.lang.Exception` and `java.lang.Throwable` match only themselves. `a.b.*` is one package, `a.b.**` includes sub-packages. Starts with `java.lang.InterruptedException`

`InterruptedException` is on the list because every `runBlocking` and `Thread.sleep` declares it. It is there to see, and it stays gone once removed: an emptied list is saved as empty. `JSONException` is reported.

## Analysis API

Everything runs inside `analyze(file) { }`, off the EDT: calling it on the EDT throws (tested). Many `analysis.api.components.*Kt` extensions are deprecated here in favour of `symbols`, `types`, `resolution`, `expressions` and `javaInterop`, so import from those. `resolveToCall` is the exception and still comes from `components`. Items marked E need `@OptIn(KaExperimentalApi::class)`.

| Need | Call | Tested |
|---|---|---|
| Resolve a call, operator or index | `KtElement.resolveToCall()?.successfulFunctionCallOrNull()` | yes |
| Property access | `successfulVariableAccessCall()`, with `.kind` for read or write. `x += 1` is a `KaCompoundAccessCall` | yes |
| Java property | `KaSyntheticJavaPropertySymbol.javaGetterSymbol`, `javaSetterSymbol` | yes |
| `for`, delegate | `KtForExpression.resolveCall()`, `KtPropertyDelegate.resolveCall()` (E) | yes |
| Super call, reference, destructuring entry | `resolveSymbol()` (E) | yes |
| Argument to parameter | `KaFunctionCall.valueArgumentMapping`. Includes trailing lambdas and `::refs` | yes |
| Contract | `KaNamedFunctionSymbol.contractEffects`, `KaContractCallsInPlaceContractEffectDeclaration.valueParameterReference.symbol` (E). Works on compiled libraries | yes |
| Inline | `isInline`, `isNoinline`, `isCrossinline` | yes |
| Scope of `launch` | `KaImplicitReceiverValue.symbol.psi` is the enclosing lambda | yes |
| Functional interface | `returnType.lowerBoundIfFlexible().expandedSymbol?.functionalInterfaceFunction` (E). `Callable { }` resolves to a `KaSamConstructorSymbol` | yes |
| Source `@Throws` | `symbol.annotations`, `ClassLiteralValue.type`. The ID is `kotlin/jvm/Throws` on the JVM | yes |
| Java `throws` | `(symbol.psi as? PsiMethod)?.throwsList` | yes |
| Compiled Kotlin `throws` | `symbol.psi?.toLightMethods()` (`org.jetbrains.kotlin.asJava`), then `throwsList`. Needs indexes | yes |
| Java type to Kotlin | `PsiType.asKaType(element)?.lowerBoundIfFlexible()?.fullyExpandedType` (E). Null for a type parameter. Without `lowerBoundIfFlexible()` the class symbol is null | yes |
| Generic `throws X` | `KaSingleCall.typeArgumentsMapping`, matched by name (E) | yes |
| Subtype | `KaType.isSubtypeOf(ClassId)` or `(KaType)` | yes |
| Catch-parameter rethrow | Resolved variable's `psi as? KtParameter`, `isCatchParameter` | yes |
| Overrides, `expect` | `allOverriddenSymbols`, `getExpectsForActual()` (E) | yes |
| Edit code | `addAnnotation` in `org.jetbrains.kotlin.idea.util`, `ShortenReferencesFacility.getInstance().shorten(element)` | yes |

`exceptions/build.gradle.kts` uses the bundled plugin `com.intellij.java`, and the module XML has `<depends>com.intellij.java</depends>`.

## Tests

A light fixture with a real JDK and the `kotlin-stdlib`, `kotlinx-coroutines-core`, `okhttp`, `okio`, `kotlin-test` and `junit` jars from Gradle. `<w>` marks the expected warnings, and a sample that doesn't compile fails. The mock JDK is too small. KMP uses a common module (JVM and Native) and a JVM module that depends on it, with the stdlib's common metadata. Tests that read another project file must allow syntax tree access to it.

`io()` is `@Throws(IOException::class)`. "In a declaring function" means one annotated the same way. Unless stated, code is in a plain public function.

| Code | Expected | Covers |
|---|---|---|
| `io()`, then in a `try` catching `IOException` or `Exception` | warning, none | basic |
| `try { io() } catch (e: FileNotFoundException) {}`, and `try { } catch (e: IOException) { io() }` | warning | subtype, N3 |
| `withContext(IO) { io() }`, repeated for `coroutineScope`, `withTimeout`, `runBlocking`, `withLock`, `use` | warning with `@Throws` fix. None inside a `try` that catches it | F1 |
| `inline fun timed(b)`, then `timed { io() }` in a declaring function. `fun safe(b: () -> Unit) { try { b() } catch (e: IOException) {} }`, then `safe { io() }` | none | F2, #2 |
| The same `safe`, but it also calls `b()` outside the `try` | warning | F2 |
| `fun later(b) { saved = b }`, then `later { io() }` | warning. None in a declaring function | unknown |
| `executor.submit(Callable { io() })`, `executor.submit { io() }` | none | F3 |
| `executor.execute { io() }`, also inside a `try` | warning | detached |
| `override fun read(): Int = io()` on `InputStream` | none | F4 |
| `override fun run() { io() }` on `Runnable` | warning, no `@Throws` fix | F4 |
| `throw AssertionError()`, `TODO()`, and `throw ApiError()` where `class ApiError : Marker, RuntimeException()` | none | F5, F6 |
| `optional.orElseThrow { IllegalStateException() }`, then with `IOException()` | none, warning | F7 |
| `try { throw t } catch (e: Exception) {}` with `t: T`, `T : Exception` | none | F8 |
| `runCatching { io() }`, `result.mapCatching { io() }`, `runCatching(::io)`, `val f = ::io` | none | list, F9 |
| `listOf(1).map(::parse)` with a throwing `parse` | warning | F9, #28 |
| `@get:Throws(IllegalStateException::class) val token`, then `token` | none. Warning with "when declared" | F11, #49 |
| In a declaring function: `list.groupBy { io() }`, `list.forEach loop@{ io() }` | none | F10, F12 |
| `if (e is IOException) return 0; throw e` and some 45 variations around `io()` | none if `IOException` is ruled out, else warning | rethrow |
| `fun Node.walk(action)` that calls itself with `{ n -> action(n) }` | as the calls to `action` decide | recursion |
| `private fun a() { a(); io() }`, called from `fun b()` | warning in `b` only. None if `b` declares it | F13, recursion |
| Local `fun inner() = io()`, called inside a `try` | none | inference |
| `okHttpCall.execute()`, `source.readUtf8()`, `connection.inputStream` | warning each | N1, N2 |
| `val x: Int get() = io()` | warning, fix on the getter | N4 |
| `class A { val s = FileInputStream("x") }` | warning. None with `class A @Throws(IOException::class) constructor()` | N5 |
| `val x by lazy { io() }` in a class | warning, try/catch fix only | N5 |
| `a + b`, `a[0]`, `for (x in a)`, `val (x) = a`, `val v by a` with throwing operators | warning each | N6 |
| `javaBean.thing = 1` with only the setter throwing | warning | N7 |
| `try { post(object : Runnable { override fun run() { io() } }) } catch (e: IOException) {}` | one warning | no duplicates |
| In a declaring function: `catch (e: Throwable) { throw e }` around `io()`, and `throw FileNotFoundException().apply { }` | none | rethrow, #51 |
| In a declaring function: `scope.launch { io() }`, `supervisorScope { launch { io() } }` | warning each | structured |
| `try { coroutineScope { launch { io() } } } catch (e: IOException) {}` | none | structured |
| `flow { emit(io()) }`, then `items.collect { io() }` | none, warning | flow |
| `throw CancellationException()`, `@Throws(CancellationException::class)` calls | none, whatever the settings | cancellation |
| `Button(onClick = { io() })` in a composable, inside a declaring function | warning, no `@Throws` fix | Compose |
| Common code calling an `expect fun` with `@Throws(IOException::class)` | warning | KMP |
| Test source, `.kts`, `@Suppress("CheckedExceptionsKotlin")`, feature off | none | special cases |
| Ignore list: `java.io.IOException`, `java.io.*`, `java.lang.Exception` | none, none, warning | 8.4 |
| Both dotfiles with one entry each | none | migration |

Fix tests, comparing before and after: `Files.createDirectories(p)` keeps its receiver (#31). `val x = io()` stays in scope. The annotation goes below KDoc. Append works for both argument forms. Add catch goes before `finally`. A composable statement offers no try/catch. All three code fixes also run through `CleanupInspectionUtil`, as Inspect Code does.

## Known misses and open questions

Accepted misses: flows, `async` awaited elsewhere, unknown lambdas inside a handling function, helpers that something overrides, and calls to a Kotlin override that throws but relies on its base method's declaration. Libraries that declare nothing, such as Retrofit suspend interfaces, can't be detected.

**Real code.** Run headlessly over the main source of two open source projects:

| Project | Files | Warnings | Notes |
|---|---|---|---|
| OkHttp 4.12.0 | 122 | 42 | All undeclared checked exceptions |
| AnkiDroid `a3e1431a` | 909 (157,000 lines) | 170 | 100 are `JSONException`, which Android's `org.json` declares on most calls |

No warning left looked wrong. That comes from reading the 70 others, OkHttp's 42 and a sample of 16 of the `JSONException` ones. Without the default ignore list they give 43 and 178, the rest being `InterruptedException`. AnkiDroid ran without all its dependencies, and code that doesn't resolve stays quiet, so a synced project will show more.

Still open:

1. **Real KMP projects.** Expect and actual are tested in a fixture, not in a Gradle project with a real Native source set.
2. **Experimental API.** Contracts, `asKaType` and `resolveCall` may change with an IDE update. They are all in `ThrowsAnalysisApi.kt`.

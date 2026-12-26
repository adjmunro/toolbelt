# Vertical map: what the design rests on

Two studies from 2026-12-26, made before any code. One traced real apps to find out what to follow and where to stop. The other looked at what Android Studio 2026.2.3 can already answer. The [design](DESIGN.md#vertical-map) has the result.

## Traced through three apps

- **Now in Android** (commit 2982e63): Hilt, Retrofit, Room, DataStore, WorkManager, Compose.
- **kotlinconf-app** (commit 2e543d6): Kotlin Multiplatform, Ktor, Metro, 16 ViewModels on one central service.
- **AnkiDroid** (commit a3e1431): old and large, with Fragments and Activities, no DI library, and its data behind a Rust library.

A script counted these. It links names in the source, and is not the compiler, so it has some false links and gaps. The maps were checked against the source in places, not all of them. For the first two apps it only read part of the code (127 of 205 and 83 of 255 files), so "everything" is really higher there. A declaration is a class, a function or a property.

| Start | Everything, both ways | Up and down, never turning | Same, as classes | The design's rules, without rule 6 |
|---|---|---|---|---|
| | declarations | declarations | boxes | boxes |
| **Now in Android** | | | | |
| function `TopicsRepository.getTopics` | 598 | 15 | 14 | 7 |
| class `TopicsRepository` | 598 | 52 | 32 | 11 |
| function `TopicScreen` | 598 | 126 | 66 | 9 |
| class `TopicViewModel` | 598 | 80 | 40 | 9 |
| class `UserDataRepository` | 598 | 119 | 42 | 21 |
| **kotlinconf-app** | | | | |
| function `YearlyApi.vote` | 571 | 38 | 20 | 7 |
| class `YearlyApi` | 571 | 102 | 57 | 21 |
| function `SessionScreen` | 571 | 202 | 69 | 8 |
| class `SessionViewModel` | 571 | 93 | 41 | 4 |
| function `ConferenceService.setFavorite` | 571 | 74 | 39 | 8 |
| class `ConferenceService` | 572 | 341 | 100 | 48 |
| **AnkiDroid** | | | | |
| function `Collection.syncCollection` | 11,794 | 32 | 11 | 4 |
| class `Collection` | 11,835 | 1,825 | 384 | 237 |
| function `Scheduler.deckDueTree` | 11,794 | 471 | 124 | 22 |
| class `Scheduler` | 11,794 | 779 | 168 | 55 |
| function `StudyOptionsFragment.refreshInterface` | 11,794 | 759 | 225 | 9 |
| class `StudyOptionsFragment` | 11,795 | 2,292 | 525 | 16 |
| function `LoginViewModel.login` | 11,794 | 120 | 36 | 8 |
| class `LoginFragment` | 11,794 | 483 | 190 | 17 |

Rule 6, which adds the sync that fills a table, makes three of them bigger: `getTopics` 9, `TopicScreen` and `TopicViewModel` 10. The script also added one box each to `setFavorite` and `SessionViewModel`, through a key-value store, which the design leaves out. It gave `SessionScreen` 9 boxes, and one of those was a mistake.

**Small isn't the same as right.** Nobody has counted the boxes that should be there and aren't. Of the functions in the data layer, the domain layer and ViewModels, 18% in Now in Android, 29% in kotlinconf-app and 48% in AnkiDroid give only one or two boxes.

**From every possible start.** Nine out of ten functions in the data layer, the domain layer and ViewModels give at most 10, 16 and 11 boxes in the three apps. In AnkiDroid, 70 of 3,181 go over 30. Of the classes, 1 of 74, 5 of 70 and 97 of 698 go over 30.

### What each rule is worth

Boxes with one rule switched off, where it matters most.

| Rule | With it | Without it |
|---|---|---|
| Only calls, property reads and writes, and function references count | 4, `SessionViewModel` | 8 |
| Only move towards the data going down, and towards the UI going up | 9, `refreshInterface` | 74 |
| Stop at an Activity or a Fragment | 16, `StudyOptionsFragment` | 72 |
| Keep a box only if it leads somewhere | 17, `LoginFragment` | 59 |
| Don't go into functions that only run a block | 16, `StudyOptionsFragment` | 26 |
| Stop at the first network or storage class | 16, `StudyOptionsFragment` | 19 |

### Hops that lose the thread

| Hop | What it needs |
|---|---|
| Interface to implementation | A search for implementations. Going down only, never up and down again to another one |
| A shared parent interface, such as `Syncable.syncWith` | Going one call further up, to see what was passed in. At the call itself the type is only the interface. Without this, `LoginViewModel` in AnkiDroid gets seven unrelated screens through `HasProgress` |
| A `MutableStateFlow` filled elsewhere | Join readers and writers, inside ViewModels only. Only tried going down, and never for a `var`. 36 of AnkiDroid's 39 ViewModel files hold something mutable |
| Up from a composable that only takes `uiState` | Follow the argument at the call. `TopicToolbar` gives 1 box without it and 6 with it, counted by hand |
| `by viewModel.uiState.collectAsStateWithLifecycle()` | Follow the local variable back to where it is set |
| WorkManager | From the worker's class to its `doWork` |
| A table that a sync fills | Functions of the same DAO that take the type being read, called by something that also uses the network |

Use cases with `operator fun invoke`, `stateIn` properties, `viewModel::onClick` and DI graphs used as objects keep the thread without a rule of their own.

### Still weak

- Where a composable screen begins. The script went up to the navigation entry. Stopping at the first composable with its own ViewModel lost both real screens of `YearlyApi.vote`.
- About half of `StudyOptionsFragment`'s 16 boxes are plumbing, such as crash reports and translations. How often a class is used doesn't tell them apart, because the real data classes are just as popular.
- By what a class is alone, 20 of 27 boxes in Now in Android got a column, 45 of 48 in kotlinconf-app, and 39 of 71 in AnkiDroid. The others are placed by what they touch. The script didn't tell Domain from Data, so that split is untested. It also decided the columns of AnkiDroid's own `Collection` and `Scheduler`, which call a library nobody has a rule for. The design puts callers of such a library in Data.
- Arrows between boxes in the same column are common: 13 of the 19 maps have some. The layout has to draw them.
- Two real implementations of one interface, or one for each build flavour, are barely tested.
- Now in Android's fakes are in main source sets, so leaving out test folders isn't enough. Only test configurations use those modules, which is how to tell.

## What Android Studio can answer

**Seen** is in the installed IDE's files. **Read** is in public source or documentation. **Unchecked** is from memory. Nobody has run any of it.

| Question | Answer | |
|---|---|---|
| What a function calls | `resolveToCall()` and `resolveToSymbol()` in the Kotlin Analysis API, which `exceptions` uses already. Avoid `resolveSymbol` and `resolveCall`, which are experimental | Seen |
| `by viewModels()`, `by inject()` | The call for a delegated property is experimental. Resolve the call in the delegate, and take the type from the property | Seen, second part unchecked |
| Who uses it | `ReferencesSearch`, with Kotlin elements. It finds `invoke` calls too | Seen |
| Uses through an interface | Not found from the implementation. Go up with `allOverriddenSymbols`, and search from there | Seen |
| Who implements it | `DefinitionsScopedSearch`. It also finds the `actual`s of an `expect` | Seen |
| Will the search be slow? | `PsiSearchHelper.isCheapEnoughToSearch` gives up at about ten files, and `login` is in 107 of AnkiDroid's. It would refuse ordinary starts, and can't judge `invoke`. So the design has a time limit instead | Seen |
| The cost of `invoke` | It follows uses of the class. If it meets something it doesn't understand, it reads every Kotlin file. In tests it throws instead, so tests won't show that | Read |
| Dagger | Android Studio's classes can be reached, but don't know `@HiltViewModel`, `@InstallIn` or `jakarta.inject` | Seen |
| Koin, Metro, kotlin-inject | Nothing bundled. Metro's annotations are ordinary source. What it generates isn't visible by default | Seen |
| Room | Table names in `@Query` have references to the entity | Seen |
| SQLDelight, Apollo | Nothing bundled for `.sq` or `.graphql`. The generated Kotlin can be searched | Seen, second part unchecked |
| Generated code | `GeneratedSourcesFilter` | Seen |

The Kotlin call hierarchy, and the classes behind it, are internal. Don't build on them.

### Only a run can tell

1. How long it takes to find the uses of an `invoke`, of a `get`, and of a class used everywhere, in a large project.
2. Whether a search from an implementation really misses the calls through its interface.
3. What `resolveToCall()` makes of `by viewModels()`, `by inject()`, and `hiltViewModel()` as a default value.
4. Whether a table name in a Kotlin `@Query` leads to the entity.
5. Whether searches cross from `commonMain` to the platforms.
6. Whether missing Metro declarations break what is around them.

### How it has to run

- Many short read actions, with pointers to the code between them. One long read action would start again at every keystroke.
- The start shows at once, then what it uses, then what uses it. Each half comes in one go, since rule 5 can't judge a box before its path is finished.
- Only the selected build variant is source to the IDE, so another variant can have other implementations and DI labels.
- Down, up and implementations need no library rules. Those are for the columns, the ends, the DI labels and the data classes.
- Android Studio's Dagger classes are left alone, because Google can change them in any release. The DI rules read the annotations.

## How to test it

- Compare a whole map as text: boxes, columns, functions, arrows and labels. Never only the number of boxes.
- One sample for each rule, with something in it that the rule removes. The test must fail when the rule is off.
- Room, Retrofit and the like come from a real library jar in the samples, or rule 10 is never put to use.
- Keep five maps checked by hand as the reference, not the script's output.
- Time the search in a real IDE. The slow way of finding `invoke` doesn't exist in tests.

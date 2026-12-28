# Vertical map

Shows everything that a function or class connects to, from network and storage up to the UI, with unrelated code left out. Click anything on it to open its line.

![The Vertical Map tool window. From left to right it has the UI, the ViewModels, domain and data, and network and storage. OrderDao on the right has an outline, as the map starts there](images/map.png)

## What it does

- **A box for each class**, with the functions and properties that take part. A composable, or any other function outside a class, has its own. The one with an outline is where the map starts.
- **Four parts.** UI also has the workers and services that start things, and "Domain and data" has as many columns as the path is long. A class goes in the first part that fits, whatever its name or package.
- **An interface** shares the box of its implementation, and is written below its name, as in `: OrderRepository`.
- **`[DataModule]`** is where Hilt, Dagger or Koin provides the class.
- **An arrow** goes from what calls to what is called. A dashed one means that a rule joined the two, such as a worker and what enqueues it.
- **The strip along the bottom** has the DTOs, entities and models, from the network to the UI. `>` means that one is made from the other, or is named like it.
- **Notes** say why the map ends somewhere. "More uses" means that the search from there ran out of time after five seconds, in either direction, and a click goes on looking. "Used through" an interface means that it has more than three implementations, and the code doesn't show which one it is.

Point at a function or select it, and its path stands out from the screen to the table. Point at a data class, and you see who uses it.

![refresh() of OrdersViewModel is selected. Its path is blue, from OrdersScreen to OrdersApi and to upsertAll() of OrderDao, and the rest has faded](images/path.png)

**When there is too much**, some of it closes. A click opens it, and so does typing the name of something inside. The right-click menu closes it again.

- More than eight screens or ViewModels become one box, such as "25 screens".
- With more than 25 boxes, a repository that is only there because another one asks for it closes, if ViewModels use it directly elsewhere. Then those furthest from the start do. "+12 boxes" says how many are behind one.
- A box with more than twelve functions lists the first ten.

It is a tool window like any other, so it can sit in a [palette](../palette/README.md), on another screen if you like.

![A palette with the Vertical Map on the left and the Module Map on the right. The pointer is on fetchStamps() of AccountRepository, and its path is blue](images/in-a-palette.png)

## Using it

Put the caret in a function, a property or a class of a Kotlin file, right-click, and choose "Show Vertical Map". A function is usually the better start, as a class has everything on it that any of its functions leads to. From a DI definition it starts with what that provides. On a data class it asks which of the functions that use it you mean.

| To | Do this |
|---|---|
| Open the code | Click a function, a class, a label, a data class or "opened by". Double click or Enter goes to the editor as well |
| Open what callers see | Right-click, "Open Interface" |
| Draw the map from somewhere else | Right-click, "Start Here". Back and Forward at the top return to earlier maps |
| Close what a click has opened | Right-click any box that came with it, "Close 25 Screens" |
| Follow a path | The left and right arrow keys. Up and down go from line to line |
| Move around | Drag, or scroll. With ⇧ you scroll sideways |
| Zoom | ⌘ scroll, pinch, ⌘+ and ⌘-, or the buttons at the top: out, in, actual size and fit everything in. The buttons and keys keep the selected box in place, or else the box the map starts at, each only while its centre is in sight below the headings, or else the middle. So "Actual Size" finds the start again from a fitted map |
| Find something | Type any part of its name |
| Keep it as text | "Copy Vertical Map as Text", in the menu of the tool window, or in the editor for a map you don't need to see |

A map is a snapshot. Once any Kotlin file changes, it says "May be out of date", and a click on that draws it again. What you click still opens the right line after an edit. During indexing it waits, and Esc cancels a search.

There are no settings except the feature's switch.

### As text

This is what "Copy Vertical Map as Text" gives for a function of a repository:

```
start: app.data.BookRepository.getBooks

boxes
ui      app.ui.BooksScreen
vm      app.ui.BooksViewModel : uiState
middle  app.data.OfflineBookRepository (app.data.BookRepository) : getBooks
end     app.data.BookDao : getAll

arrows
app.data.OfflineBookRepository -> app.data.BookDao
app.ui.BooksScreen -> app.ui.BooksViewModel
app.ui.BooksViewModel -> app.data.OfflineBookRepository

labels
app.data.OfflineBookRepository : app.data.DataModule.bindsBooks

opened by
app.ui.BooksScreen : app.AppNavigation

data
app.data.Book
app.data.BookEntity
```

The first word of a box is its part: `middle` is domain and data, and `end` is network and storage. `~>` is a dashed arrow.

## How it works

### The search

[`verticalMap`](src/main/kotlin/nz/adjmunro/toolbelt/verticalmap/VerticalMaps.kt) is the entry point, and lists what it can't see.

[`Walk`](src/main/kotlin/nz/adjmunro/toolbelt/verticalmap/Walk.kt) has every rule about where to go and what to keep, with the numbers from [the study](../docs/vertical-map-study.md#the-rules-exactly). It knows nothing about the IDE.

[`Code`](src/main/kotlin/nz/adjmunro/toolbelt/verticalmap/Code.kt) asks the IDE, in many short read actions, and remembers the answers for one map. To find what uses a function, it looks its name up in the word index and then resolves only the functions that have it. [`BodyReader`](src/main/kotlin/nz/adjmunro/toolbelt/verticalmap/BodyReader.kt) reads what one function does.

[`library`](src/main/kotlin/nz/adjmunro/toolbelt/verticalmap/library) has a small rule for each library: Hilt and Dagger, Koin, Retrofit and others with the same annotations, Ktor, Room, DataStore, SharedPreferences, WorkManager, Paging, Compose Navigation, and navigation generated from `@Destination`. To add one, implement [`LibraryRule`](src/main/kotlin/nz/adjmunro/toolbelt/verticalmap/library/LibraryRule.kt) and put it in the list there.

It doesn't use the IDE's own search for usages. That reads every Kotlin file if it doesn't understand how an `invoke` is used, and finds calls through an interface only from the interface.

### The picture

[`VerticalMap`](src/main/kotlin/nz/adjmunro/toolbelt/verticalmap/VerticalMap.kt) is what the search hands over. Everything from here on knows the code only by name and by pointers that survive an edit.

[`Folds`](src/main/kotlin/nz/adjmunro/toolbelt/verticalmap/picture/Folds.kt) decides what closes, and [`layOutColumns`](src/main/kotlin/nz/adjmunro/toolbelt/verticalmap/picture/ColumnLayout.kt) finds a place for the rest. It orders each column so that few arrows cross, and an arrow inside a column leads down to the next box if it can. The same map always looks the same. Neither knows anything about Swing.

[`MapPicture`](src/main/kotlin/nz/adjmunro/toolbelt/verticalmap/picture/MapPicture.kt) measures the text and puts it all together, off the EDT. [`VerticalCanvas`](src/main/kotlin/nz/adjmunro/toolbelt/verticalmap/picture/VerticalCanvas.kt) shows it. Moving, zooming, selecting and typing come from [`canvas`](../canvas/README.md), which the module map uses too. [`Paths`](src/main/kotlin/nz/adjmunro/toolbelt/verticalmap/picture/Paths.kt) follows a function up to the screens and down to the data, and never up and down again.

[`VerticalMapPanel`](src/main/kotlin/nz/adjmunro/toolbelt/verticalmap/VerticalMapPanel.kt) is the tool window. It runs one search at a time and keeps the last 30 maps. [`KotlinChanges`](src/main/kotlin/nz/adjmunro/toolbelt/verticalmap/KotlinChanges.kt) counts edits, from the first map on. Switched off, the feature forgets its maps and counts nothing.

With 60 boxes and 300 functions, a frame takes about 5 ms, and the layout less than 0.1 s.

## Limits

- What it can't see is in the comment on [`verticalMap`](src/main/kotlin/nz/adjmunro/toolbelt/verticalmap/VerticalMaps.kt).
- A class that calls Ktor or builds its own Retrofit is an end, so whatever else it uses isn't on the map. With DataStore or SharedPreferences it is only one if the function leads nowhere else.
- From the function with the app's navigation in it, the screens it opens aren't followed. Start from a screen instead.
- A class that only hands things on to a crash reporter, analytics, a logger or an image loader is left out, even if it reads preferences.
- In a DI module with hundreds of definitions, or a function of thousands of lines, Kotlin itself works out the types in one go. That takes up to a fifth of a second, and starts again if you type a new declaration in the meantime.
- A class that DI provides in place of a network or storage class counts as one, even if it only reads a file.
- If two functions of a class have the same name, they share a line, and a click asks which one you mean.
- "Screens" that fold also count the workers, dialogs and small composables in that part.
- One data class is only known to be made from another if there is a function for it, such as `fun OrderEntity.toOrder(): Order`. Otherwise it goes by their names.

[Back to Toolbelt](../README.md)

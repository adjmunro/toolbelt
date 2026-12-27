# Vertical map

Finds everything that a class or function connects to, from network and storage up to the UI, with unrelated code left out. For now it gives you text. There is no picture yet.

## What it does

Put the caret in a function, a property or a class of a Kotlin file, right-click, and choose "Copy Vertical Map as Text". This is what comes out for a function of a repository:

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

- **Boxes** are classes, with the functions and properties that take part. A composable, or any other function outside a class, has its own. The first word is the part it belongs to: `ui`, `vm` for ViewModels, `middle` for domain and data, and `end` for network and storage.
- **Arrows** go from what calls to what is called. `~>` means that a rule joined the two, such as a worker and what enqueues it.
- **Labels** are the definitions in Hilt, Dagger or Koin that provide a class.
- **Notes** say why the map ends somewhere. "More uses" means that the search from there ran out of time after five seconds, in either direction. "Used through" an interface means that it has more than three implementations, and the code doesn't show which one it is.

From a class it starts with everything the class has. From a DI definition it starts with what that provides.

## Using it

The action is in the editor's context menu, in Kotlin files. You can cancel the progress bar, and go on typing in the meantime. During indexing it waits. There are no settings except the feature's switch.

## How it works

[`verticalMap`](src/main/kotlin/nz/adjmunro/toolbelt/verticalmap/VerticalMaps.kt) is the entry point, and lists what it can't see.

[`Walk`](src/main/kotlin/nz/adjmunro/toolbelt/verticalmap/Walk.kt) has every rule about where to go and what to keep, with the numbers from [the study](../docs/vertical-map-study.md#the-rules-exactly). It knows nothing about the IDE.

[`Code`](src/main/kotlin/nz/adjmunro/toolbelt/verticalmap/Code.kt) asks the IDE, in many short read actions, and remembers the answers for one map. To find what uses a function, it looks its name up in the word index and then resolves only the functions that have it. [`BodyReader`](src/main/kotlin/nz/adjmunro/toolbelt/verticalmap/BodyReader.kt) reads what one function does.

[`library`](src/main/kotlin/nz/adjmunro/toolbelt/verticalmap/library) has a small rule for each library: Hilt and Dagger, Koin, Retrofit and others with the same annotations, Ktor, Room, DataStore, SharedPreferences, WorkManager, Paging, Compose Navigation, and navigation generated from `@Destination`. To add one, implement [`LibraryRule`](src/main/kotlin/nz/adjmunro/toolbelt/verticalmap/library/LibraryRule.kt) and put it in the list there.

It doesn't use the IDE's own search for usages. That reads every Kotlin file if it doesn't understand how an `invoke` is used, and finds calls through an interface only from the interface.

## Limits

- What it can't see is in the comment on [`verticalMap`](src/main/kotlin/nz/adjmunro/toolbelt/verticalmap/VerticalMaps.kt).
- A class that calls Ktor or builds its own Retrofit is an end, so whatever else it uses isn't on the map. With DataStore or SharedPreferences it is only one if the function leads nowhere else.
- From the function with the app's navigation in it, the screens it opens aren't followed. Start from a screen instead.
- A class that only hands things on to a crash reporter, analytics, a logger or an image loader is left out, whatever it reads.
- In a DI module with hundreds of definitions, or a function of thousands of lines, Kotlin itself works out the types in one go. That takes up to a fifth of a second, and starts again if you type a new declaration in the meantime.
- A class that DI provides in place of a network or storage class counts as one, even if it only reads a file.
- It doesn't fold anything, so a central class can give a long text.

[Back to Toolbelt](../README.md)

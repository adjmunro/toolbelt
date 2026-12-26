# Rainbow brackets and indent guides

Colours brackets, tags and indent guides by how deeply they are nested.

![A Kotlin class in which each pair of brackets has the colour of its depth. A thick green line marks the block the caret is in](images/nesting-depth.png)

## What it does

- Round, square and curly brackets get one of seven colours by depth. After seven, the colours repeat.
- Angle brackets count only around type arguments and type parameters. A "less than" is never coloured.
- Brackets in comments and plain strings stay as they are. Those in a Kotlin string template are coloured, because they are code.
- In XML and HTML, the tag's name and its delimiters take the colour of the element's depth.
- Indent guides use the same colours. The guide of the caret's scope is thicker.

It works in Kotlin, `.kts`, Groovy, Java, XML, HTML, JSON, TOML and YAML.

You can also fade every bracket outside the caret's scope. This is off by default.

![The same code with the caret inside a lambda. Brackets outside that lambda are dim](images/fade-outside-scope.png)

## Using it

It starts by itself. The options are in Settings, Tools, Toolbelt, Brackets.

| Setting | Default |
|---|---|
| Round, square, curly and angle brackets, XML and HTML tags | All on |
| Colour indent guides by depth | On |
| Highlight the guide of the caret's scope | On |
| Fade brackets outside the caret's scope | Off |
| Opacity of faded brackets | 30% |
| Skip files larger than | 1000 KB |

The colours are in Settings, Editor, Color Scheme, Toolbelt Brackets, with a set for light themes and one for dark. This module has no actions.

## How it works

[`BracketScanner`](src/main/kotlin/nz/adjmunro/toolbelt/brackets/BracketScanner.kt) walks the file's syntax tree once after each edit and notes every bracket with its depth. The tree already knows a type argument from a comparison, so nothing has to guess from the text. [`BracketGrammar`](src/main/kotlin/nz/adjmunro/toolbelt/brackets/BracketGrammar.kt) says which tokens count in each language. The scan resolves nothing, so it also works while the IDE is indexing.

The scan and the highlighters run off the EDT, as [a highlighting pass](src/main/kotlin/nz/adjmunro/toolbelt/brackets/BracketsPass.kt). [`BracketsService`](src/main/kotlin/nz/adjmunro/toolbelt/brackets/BracketsService.kt) keeps the last result and changes only the highlighters that differ. Moving the caret starts no new scan. [`EditorScope`](src/main/kotlin/nz/adjmunro/toolbelt/brackets/EditorScope.kt) looks up the scope in the last result, and fades only the brackets on or near the screen.

## Limits

- While either kind of guide is on, these replace the IDE's own guides in the languages above. Diff viewers keep the IDE's.
- Hiding the IDE's guides uses internal API, which a new version of the IDE may change. [`PlatformGuides`](src/main/kotlin/nz/adjmunro/toolbelt/brackets/PlatformGuides.kt) says what happens then.

[Back to Toolbelt](../README.md)

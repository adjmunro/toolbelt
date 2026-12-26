# Bongo cat

A cat that drums along above the caret as you type.

![The cat above a line of code, with one paw down on the last letter typed](images/typing.png)

## What it does

Each key you type in an editor brings down the other paw. Half a second after the last key it lifts both paws, and half a second later it is gone. After 20 or more quick keys and a pause it says "BAM!", grows and fades.

![The cat with both paws down and "BAM!" above it, half faded](images/bam.png)

If there is no room above the caret, the cat sits below the line. The mouse goes straight through it.

## Using it

It starts by itself and has no actions. To stop it, turn it off in Settings, Tools, Toolbelt. Its options are on the page underneath, Bongo Cat.

| Setting | Default |
|---|---|
| Size | 100% |
| Opacity | 100% |
| BAM! effect | On |

## How it works

[`BongoCatTypingListener`](src/main/kotlin/nz/adjmunro/toolbelt/bongocat/BongoCatTypingListener.kt) is the only part that hears typing. The IDE hands it each character, and it passes on only that a key was typed, and in which editor. Nothing reads, stores or sends the character. [A test](src/test/kotlin/nz/adjmunro/toolbelt/bongocat/TypedCharacterTest.kt) checks the compiled code for that.

[`Drumming`](src/main/kotlin/nz/adjmunro/toolbelt/bongocat/Drumming.kt) picks the picture from the times of the keys alone. [`BongoCat`](src/main/kotlin/nz/adjmunro/toolbelt/bongocat/BongoCat.kt) is a small component on top of the editor. The pictures load once, off the EDT. The timer stops when the cat has gone.

If anything in here fails, the cat goes away and you can keep typing. It stays away until you switch it off and on, or restart the IDE.

## Limits

- With several carets, the cat follows the main one.
- One-line fields, consoles and diff viewers have no cat.

## The pictures

**Toolbelt's licence doesn't cover the cat.** That goes for the pictures in this module and the screenshots on this page. The art isn't ours, and we don't have the artist's permission. [NOTICE.md](../NOTICE.md#bongo-cat-pictures) says what we know about where it came from.

[Back to Toolbelt](../README.md)

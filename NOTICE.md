# Notices

Toolbelt is Copyright (C) 2026 Adam Munro.

It is free software. You can redistribute it and change it under the terms of the GNU General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version. It comes without any warranty. The full text is in [LICENSE](LICENSE).

## Additional permission

Toolbelt only runs inside an IDE, and not every part of those IDEs is free software. So, as section 7 of the GNU GPL version 3 allows:

> If you modify Toolbelt, or any covered work, by linking or combining it with Android Studio, a JetBrains IDE, or the plugins they come with (or a modified version of any of those), containing parts covered by the terms of their own licences, the licensors of Toolbelt grant you additional permission to convey the resulting work.

## Bongo cat pictures

**The licence above does not cover these.** They aren't ours, and we don't have the artist's permission. If you are the artist and want them gone, open an issue and we'll take them out. If you share something based on Toolbelt, take them out or ask the artist first.

Files: `bongo_left.png`, `bongo_right.png`, `bongo_middle.png` and `bongo_bam.png` in `bongocat/src/main/resources/nz/adjmunro/toolbelt/bongocat/`. The screenshots in `bongocat/images/` show them too.

- StrayRogue drew the original cat animation in May 2018. DitzyFlama added the bongos. We found no general licence from either.
- The left, right and middle pictures are byte-identical to files in [Hajiie/BongoCat](https://github.com/Hajiie/BongoCat). We don't know who made those files.
- We copied all four from [timan1802/typing-bongo-cat](https://github.com/timan1802/typing-bongo-cat) at commit `4b61a57`. The "BAM!" picture first appears in that repo.
- Both plugins say MIT on JetBrains Marketplace. Neither repo has a licence file, credits the artist or shows permission to use the art, so don't rely on that label.

## Credits

Most of Toolbelt's features started as ideas in these plugins. Thank you to the people who made them. Toolbelt's own code is written from scratch and contains none of theirs.

| Plugin | By | Its licence | Toolbelt feature | Did we read its code? |
|---|---|---|---|---|
| [Rainbow Brackets](https://plugins.jetbrains.com/plugin/10080) | izhangzhihao | Proprietary now, GPL-3.0 and Apache-2.0 before | Brackets and indent guides | No |
| [GitToolBox](https://plugins.jetbrains.com/plugin/7499) | Lukasz Zielinski | Proprietary | Git blame | No |
| [Commit Spotlight](https://github.com/t-p-white/commit-spotlight) | twhite | GPL-3.0 | Diff base | No |
| [CatalogLens](https://github.com/TonyGnk/catalog-lens) | TonyGnk | Apache-2.0 | Version catalogues | Yes |
| [Gradle Version Catalogs](https://github.com/5peak2me/gradle-version-catalogs-intellij-plugin) | 5peak2me, from F43nd1r's plugin | Apache-2.0 | Version catalogues | Yes |
| [Gradle Project Paths](https://github.com/SimonMarquis/Gradle-Project-Paths) | Simon Marquis | MIT | Gradle project paths | No |
| [KMP Expect/Actual Tracker](https://github.com/abhijeetk97/kmp-expect-actual-tracker) | abhijeetk97 | Apache-2.0 | Expect and actual | Yes |
| [Kotlin Mismatch Hints](https://github.com/serras/kotlin-mismatch-hints) | serras | MIT on Marketplace, no licence file | Type mismatch hints | No |
| [Csense Kotlin Checked Exceptions](https://github.com/csense-oss/idea-kotlin-checked-exceptions) | csense-oss | MIT | Checked exceptions | Yes |
| [Typing Bongo Cat](https://github.com/timan1802/typing-bongo-cat) | timan1802 | MIT on Marketplace, no licence file | Bongo cat | Yes |

We also read the source of the [IntelliJ Platform](https://github.com/JetBrains/intellij-community) (Apache-2.0) to learn how to use it, and of [gh-stack](https://github.com/github/gh-stack) to learn where it records the branches of a stack.

The Gradle wrapper in `gradle/wrapper` is Gradle's own, under Apache-2.0.

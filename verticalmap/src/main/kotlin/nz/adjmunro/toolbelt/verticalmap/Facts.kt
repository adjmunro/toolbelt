package nz.adjmunro.toolbelt.verticalmap

import com.intellij.psi.SmartPsiElementPointer
import org.jetbrains.kotlin.psi.KtElement

// What the walk knows of the code. None of it holds on to a syntax tree, so it outlives the read action it was made in.

/** A class, or a function or property outside any class. Each has a box. */
internal class Place(
    /** Its file and its name, which tell it from others of the same name. */
    val key: String,
    /** The name of its box. A companion object shares that of its class. */
    val name: String,
    /** What code that uses the class calls it. */
    val shortName: String,
    val code: CodePointer,
    val isClass: Boolean,
    /** An interface, or an abstract or `expect` class: an object of it is always one of another class. */
    val isAbstract: Boolean,
    /** For a companion object, the class it shares a box with. */
    val outer: Place? = null,
) {
    override fun equals(other: Any?) = other is Place && key == other.key
    override fun hashCode() = key.hashCode()
    override fun toString() = name
}

/** A function or property as it is written, or the code that runs when an object of a class is made. */
internal class Member(
    val key: String,
    /** Null for the code that runs when an object is made. */
    val name: String?,
    val code: CodePointer,
    /** The class it is written in, or itself if that is none. A subclass has it too. */
    val writtenIn: Place,
    val isComposable: Boolean,
    /** Without a body, so that someone else has it. */
    val isAbstract: Boolean,
    /** False for a constructor parameter or the like, from which nothing leads on. */
    val hasCode: Boolean,
) {
    val isInit: Boolean get() = name == null

    override fun equals(other: Any?) = other is Member && key == other.key
    override fun hashCode() = key.hashCode()
    override fun toString() = key.substringAfterLast('/')
}

/**
 * One step of a path: [member] as the class [place] has it. A subclass that inherits a function makes a step of its own,
 * as that function may lead somewhere else for it.
 */
internal data class Step(
    val place: Place,
    val member: Member,
    /** Which class a parameter turned out to have, by its number, where its type leaves it open. See [Receiver.Parameter]. */
    val given: Map<Int, Place> = emptyMap(),
) {
    /** Whether [other] is this, or this for a certain class. An argument that a call leaves out can be of any. */
    fun covers(other: Step) = place == other.place && member == other.member && given.all { (index, type) -> (other.given[index] ?: type) == type }
}

/** Something that the code of a [Member] does. */
internal sealed interface Use

/** It calls a library, or reads a property of one. */
internal class LibraryUse(
    val call: LibraryCall,
    /** Classes of the project that the call names between angle brackets or as `X::class`. */
    val named: List<Place>,
) : Use

/** It uses a function, property or constructor of the project. */
internal class OwnUse(
    /** As the static type has it, which may be the one of an interface. */
    val member: Member,
    /** What it is called on. Null outside a class, and for the members of an object. */
    val receiver: Receiver?,
    val isWrite: Boolean,
    /** Whether it has a block after its brackets. */
    val hasBlock: Boolean,
    /** Whether what it writes or passes on comes from a parameter of the function it is in. */
    val passesParameter: Boolean,
    /** What it passes for parameters whose type is an interface or an abstract class, by their number. */
    val arguments: Map<Int, Receiver>,
    /** The kind of block it is in, if a library shows what is in there as a screen. */
    val opening: Opening?,
    /** The composables of the project in the block of [opening] that get to see this. */
    val screens: List<Step>,
) : Use

/** What a function is called on, or what is passed to one. */
internal sealed interface Receiver {
    /** Its own class, whichever subclass that is. */
    data object Self : Receiver

    /** `super`, so the inherited function and not the one that overrides it. */
    data object Super : Receiver

    /** The number of the parameter it comes in through. [EXTENSION] is what an extension function is called on. */
    data class Parameter(val index: Int, val type: Place) : Receiver {
        companion object {
            const val EXTENSION = -1
        }
    }

    data class Of(
        val type: Place,
        /** The annotations of the property it is kept in, which may say which of several the DI is to provide. */
        val annotations: Set<String> = emptySet(),
    ) : Receiver

    /** Its static type, unless that is the class around it. */
    fun type(): Place? = when (this) {
        is Of -> type
        is Parameter -> type
        else -> null
    }
}

/** A member of a library, by qualified names. */
internal class LibraryCall(
    val name: String,
    /** The class that has it. Null outside a class. */
    val owner: String?,
    /** For an extension, the class it extends. */
    val receiver: String?,
    val isFunction: Boolean,
    val isComposable: Boolean,
) {
    val packageName: String get() = owner?.substringBeforeLast('.') ?: name.substringBeforeLast('.')
}

internal enum class Reach {
    NETWORK,
    STORAGE,

    /** A key-value store. Many a class keeps a switch in one, and is about something else. */
    SETTINGS,
}

internal enum class Opening {
    /** The composable is a screen that navigation opens. */
    NAVIGATION,

    /** The composable is the content of an Activity, a Fragment or a window. */
    CONTENT,
}

/** Where DI says how a type is provided. */
internal class Definition(
    val provides: List<Place>,
    /** The classes it can give, in most cases one. Empty if only a library or another definition knows. */
    val makes: List<Place>,
    /** What each of [makes] gets around, from the outside in. */
    val wraps: List<Place>,
    val label: CodeLink,
    val annotations: Set<String>,
    /** Whether it puts the object together itself. */
    val isMaker: Boolean,
    /** Whether it asks another container, which has a definition of its own. */
    val passesOn: Boolean,
    /** Where it is, to find the one at the caret. */
    val range: SmartPsiElementPointer<out KtElement>,
)

/** Code that may use what was searched for. */
internal class Site(
    val place: Place,
    val member: Member,
    /** What it calls it there. Null if it can be behind any name. */
    val words: Set<String>?,
)

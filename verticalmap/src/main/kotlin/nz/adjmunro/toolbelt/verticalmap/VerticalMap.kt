package nz.adjmunro.toolbelt.verticalmap

import com.intellij.psi.SmartPsiElementPointer
import org.jetbrains.kotlin.psi.KtDeclaration

/**
 * What a class or function connects to, from network and storage up to the UI. It is a snapshot, and knows nothing of
 * whatever shows it. Names are qualified, as two modules can have a class of the same name.
 */
data class VerticalMap(
    /** What it was drawn for, as the user picked it. That can be an interface, which shares a box with its implementation. */
    val start: String,
    val boxes: List<MapBox>,
    val arrows: List<MapArrow>,
    /** The DTOs, entities and models that the functions on the map take and return. */
    val data: List<MapData>,
    /** Which function leads to which, for each arrow and inside each box. A path from a screen to a table is a chain of these. */
    val calls: List<MapCall>,
    /** Where [start] is on the map. More than one if several classes implement it. */
    val startsAt: List<MapSpot>,
    /** Whether nothing leads to an end. Then the map only shows what is next to the start. */
    val leadsNowhere: Boolean,
)

/** With more boxes than this, a map is too big to take in, and some of them close. */
const val MANY_BOXES: Int = 25

/** Where a box goes, from left to right. */
enum class Part { UI, VIEW_MODEL, MIDDLE, END }

/** A class, or a function or property outside any class. */
data class MapBox(
    val name: String,
    val part: Part,
    /** For [Part.END], whether that is the network and not storage. */
    val isNetwork: Boolean,
    /**
     * For [Part.MIDDLE], whether a ViewModel names it, on this map or not. It then has a map of its own, and can close on one
     * that has too many boxes. Finding out takes a search, so it is only true if there are more than [MANY_BOXES].
     */
    val isAskedByViewModels: Boolean,
    /** Interfaces that share the box, because this is what callers get for them. */
    val interfaces: List<String>,
    /** Only those on the path. Empty for a box that is a function itself. */
    val functions: List<MapFunction>,
    /** The DI definitions that provide it. */
    val labels: List<CodeLink>,
    /** Other DI definitions, which only pass on what one of [labels] makes. */
    val passedOnBy: List<CodeLink>,
    /** What opens it, if it is a screen. */
    val openedBy: List<CodeLink>,
    val notes: List<MapNote>,
    /** More than one for an `expect` and its `actual`, and for functions of the same name. */
    val code: List<CodePointer>,
)

/** A function or property. More than one pointer means overloads. */
data class MapFunction(val name: String, val code: List<CodePointer>)

/** From what calls to what is called, by the names of the boxes. */
data class MapArrow(
    val from: String,
    val to: String,
    /** Whether a rule joined the two. A solid one is in the code. */
    val isDashed: Boolean,
)

/** A function or property that a box lists, or without [function] the box itself: its constructor, or a function with a box of its own. */
data class MapSpot(val box: String, val function: String?)

/** From what calls to what is called, or from state to what writes it. */
data class MapCall(val from: MapSpot, val to: MapSpot)

/** A DTO, entity or model, and the functions that take or return it. */
data class MapData(val name: String, val code: CodePointer, val usedBy: List<MapSpot>)

/** Something to show by name that a click can open. */
data class CodeLink(val name: String, val code: CodePointer)

typealias CodePointer = SmartPsiElementPointer<out KtDeclaration>

/** Why the map ends at a box that doesn't look like an end. */
sealed interface MapNote {
    /** There are too many implementations of [type] to follow all of them, and the code doesn't show which one it is. */
    data class UsedThrough(val type: String) : MapNote

    /** The search from here ran out of time, so it may have more uses, or use more itself. */
    data object MoreUses : MapNote
}

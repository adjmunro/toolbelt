package nz.adjmunro.toolbelt.catalogs

import java.io.ByteArrayInputStream
import java.io.IOException
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants
import javax.xml.stream.XMLStreamException

/** Reads Maven's XML as a stream, so nothing a server sends gets built into a tree. */
internal object MavenXml {
    fun versions(metadata: ByteArray): Set<String> {
        val result = LinkedHashSet<String>()
        read(metadata, maxDepth = 4) { path, text -> if (path == "metadata/versioning/versions/version") result += text }
        return result
    }

    /** Text by path without `project/`, such as `scm/url`. Of repeated elements, only the first counts. */
    fun pom(pom: ByteArray): Map<String, String> {
        val result = HashMap<String, String>()
        read(pom, maxDepth = 4) { path, text -> result.putIfAbsent(path.substringAfter('/', ""), text) }
        return result
    }

    /** Calls [found] for the text of every element that isn't blank and isn't deeper than [maxDepth]. */
    private fun read(bytes: ByteArray, maxDepth: Int, found: (path: String, text: String) -> Unit) {
        try {
            val reader = FACTORY.createXMLStreamReader(ByteArrayInputStream(bytes))
            val path = ArrayDeque<String>()
            val text = StringBuilder()
            var depth = 0
            while (reader.hasNext()) when (reader.next()) {
                XMLStreamConstants.START_ELEMENT -> {
                    if (++depth <= maxDepth) path.addLast(reader.localName)
                    text.setLength(0)
                }
                XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> if (depth <= maxDepth) text.append(reader.text)
                XMLStreamConstants.END_ELEMENT -> {
                    if (depth-- <= maxDepth) {
                        text.trim().ifEmpty { null }?.let { found(path.joinToString("/"), it.toString()) }
                        path.removeLast()
                    }
                    text.setLength(0)
                }
            }
        } catch (_: XMLStreamException) {
            throw IOException("Not XML")
        }
    }

    private val FACTORY: XMLInputFactory = XMLInputFactory.newDefaultFactory().apply {
        setProperty(XMLInputFactory.SUPPORT_DTD, false)
        setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
    }
}

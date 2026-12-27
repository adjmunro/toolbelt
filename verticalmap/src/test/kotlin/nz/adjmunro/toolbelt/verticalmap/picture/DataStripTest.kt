package nz.adjmunro.toolbelt.verticalmap.picture

import junit.framework.TestCase
import nz.adjmunro.toolbelt.verticalmap.Conversion

/** The data classes along the bottom. */
class DataStripTest : TestCase() {
    private fun strip(text: String, vararg conversions: Pair<String, String>): String {
        val map = madeUpMap(
            """
            vm* ShopViewModel : state
            middle ShopRepository : get
            net ShopApi : fetch
            end ShopDao : getAll
            ShopViewModel.state > ShopRepository.get
            ShopRepository.get > ShopApi.fetch
            ShopRepository.get > ShopDao.getAll
            """.trimIndent() + "\n" + text.trimIndent(),
        )
        return stripOf(map, conversions.map { Conversion(it.first, it.second) }.toSet())
            .joinToString(" | ") { group -> group.joinToString("") { (if (it.isMadeFromLast) " > " else " ") + it.data.name }.trim() }
    }

    fun `test classes of the same thing go from the network to the UI`() = assertEquals(
        "NetworkShop > ShopEntity > Shop > FollowableShop",
        strip(
            """
            data FollowableShop : ShopViewModel.state
            data Shop : ShopRepository.get
            data ShopEntity : ShopDao.getAll
            data NetworkShop : ShopApi.fetch
            """,
        ),
    )

    fun `test an order does not turn into a pickup`() = assertEquals(
        "OrderDto > OrderEntity > Order | Pickup",
        strip(
            """
            data Order : ShopRepository.get
            data OrderDto : ShopApi.fetch
            data OrderEntity : ShopDao.getAll
            data Pickup : ShopViewModel.state
            """,
        ),
    )

    fun `test one that is made from another belongs to it, whatever it is called`() {
        val text = """
            data Order : ShopRepository.get
            data Receipt : ShopApi.fetch
            data Pickup : ShopViewModel.state
        """
        assertEquals("Receipt | Order | Pickup", strip(text))
        assertEquals("Receipt > Order | Pickup", strip(text, "Receipt" to "Order"))
    }

    fun `test two of the same kind have no arrow between them`() = assertEquals(
        "PopulatedShop ShopEntity > Shop",
        strip(
            """
            data ShopEntity : ShopDao.getAll
            data PopulatedShop : ShopDao.getAll
            data Shop : ShopRepository.get
            """,
        ),
    )

    fun `test a word that is only part of the name is no reason`() = assertEquals(
        "ShopOwnerDto | ShopEntity",
        strip("data ShopOwnerDto : ShopApi.fetch\ndata ShopEntity : ShopDao.getAll"),
    )
}

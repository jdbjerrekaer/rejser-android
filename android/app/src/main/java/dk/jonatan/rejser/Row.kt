package dk.jonatan.rejser

/** One line in the list. [ok] is what OK does, [okText] says so in the grey line. */
class Row(
    val name: String, val sub: String = "", val right: String = "", val alert: String = "",
    val call: Call? = null, val showsClock: Boolean = false, val cancelled: Boolean = false, val strong: Boolean = false, val quiet: Boolean = false, val greyTime: Boolean = false, val trip: Boolean = false,
    val number: String = "", val rail: Triple<Int, Int, Boolean>? = null, val big: String = "", val place: String = "", val head: String = "", val chain: String = "", val later: List<Trip> = emptyList(),
    val icon: Int = 0, val iconSays: String = "",
    val key: String = name + sub, val okText: String = "", val hold: (() -> Unit)? = null, val ok: (() -> Unit)? = null,
) {
    val large get() = !trip && (big.isNotEmpty() || head.isNotEmpty())
    private val look = listOf(name, sub, right, alert, call, showsClock, cancelled, strong, quiet, greyTime, trip, number, rail, big, place, head, chain, later, icon, iconSays, key)
    fun looksLike(o: Row) = look == o.look
}

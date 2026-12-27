package android.content

abstract class Context {
    fun getSharedPreferences(name: String, mode: Int): SharedPreferences = TODO()
    fun startActivity(intent: Intent) {}
}
class Intent(context: Context, target: Class<*>)
interface SharedPreferences {
    fun getString(key: String, default: String?): String?
    fun getBoolean(key: String, default: Boolean): Boolean
    fun edit(): Editor
    interface Editor {
        fun putString(key: String, value: String?): Editor
        fun apply()
    }
}

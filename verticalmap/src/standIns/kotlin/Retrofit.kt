package retrofit2

class Response<T> {
    val isSuccessful: Boolean get() = true
    fun body(): T? = null
}
class Retrofit private constructor() {
    fun <T> create(service: Class<T>): T = TODO()
    class Builder {
        fun baseUrl(url: String): Builder = this
        fun build(): Retrofit = TODO()
    }
}

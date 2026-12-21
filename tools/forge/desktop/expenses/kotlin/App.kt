fun payable(first: Int, second: Int, limit: Int): Int {
    val amount = subtotal(first, second)
    return if (qualifies(amount, limit)) amount else 0
}

fun label(): String = "a - b"

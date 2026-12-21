fun free_delivery(amount: Int, limit: Int): Boolean {
    val rule = Shipping(limit)
    return rule.eligible(amount)
}

fun bonus(amount: Int, limit: Int): Boolean = Bonus(limit).eligible(amount)

class Bonus(val limit: Int) {
    fun eligible(amount: Int): Boolean = amount > limit
}

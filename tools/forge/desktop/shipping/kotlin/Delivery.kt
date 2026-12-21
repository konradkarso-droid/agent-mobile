class Shipping(val limit: Int) {
    fun eligible(amount: Int): Boolean = meets(amount)
    fun meets(amount: Int): Boolean = amount > this.limit
}

class Account(var balance: Int) {
    fun apply(delta: Int) {
        balance -= delta
    }

    fun current(): Int = balance
}

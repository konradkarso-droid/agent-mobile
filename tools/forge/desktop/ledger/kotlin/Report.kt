fun balance(opening: Int, changes: IntArray): Int {
    val account = Account(opening)
    for (delta in changes) {
        account.apply(delta)
    }
    return account.current()
}

from account import Account


def balance(opening: int, changes: list[int]) -> int:
    account = Account(opening)
    for delta in changes:
        account.apply(delta)
    return account.current()

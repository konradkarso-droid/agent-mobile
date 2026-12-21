class Account:
    def __init__(self, opening: int):
        self.balance = opening

    def apply(self, delta: int):
        self.balance -= delta

    def current(self) -> int:
        return self.balance

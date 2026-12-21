class Bonus:
    def __init__(self, limit: int) -> None:
        self.limit = limit

    def eligible(self, amount: int) -> bool:
        return amount > self.limit

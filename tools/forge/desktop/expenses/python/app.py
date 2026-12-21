from amounts import subtotal
from limits import qualifies


def payable(first: int, second: int, limit: int) -> int:
    amount = subtotal(first, second)
    return amount if qualifies(amount, limit) else 0


def label() -> str:
    return "a - b"

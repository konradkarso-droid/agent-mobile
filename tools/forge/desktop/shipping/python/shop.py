from delivery import Shipping
from bonus import Bonus


def free_delivery(amount: int, limit: int) -> bool:
    rule = Shipping(limit)
    return rule.eligible(amount)


def bonus(amount: int, limit: int) -> bool:
    return Bonus(limit).eligible(amount)

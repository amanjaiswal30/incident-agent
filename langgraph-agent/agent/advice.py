"""What earlier incidents taught, as text for the model. It is advice, so it gets no evidence ID and can't be quoted as proof."""
from . import evidence


def times(count: int) -> str:
    return f" ({count} times)" if count > 1 else ""


def known_cause(row: dict) -> str:
    return (f"- {row['actual']}{times(row['times'])}." + (f" Fixed by {row['fixed_by']}." if row.get("fixed_by") else "")
            + (f" How to tell: {row['note']}" if row["note"] else ""))


def mistake(row: dict) -> str:
    return (f"- Concluded {row['concluded']}, but it was {row['actual']}{times(row['times'])}."
            + (f" How to tell: {row['note']}" if row["note"] else ""))


def earlier_round(row: dict) -> str:
    diagnosis = row["diagnosis"]
    action = diagnosis["proposedAction"]
    return (f"- Round {row['round']} concluded {diagnosis.get('faultType')} in {diagnosis.get('component')}. A person approved "
            f"{action['tool']} {evidence.arguments(action)} and it ran, but the alert kept firing.")


def already_tried(action, rounds: list) -> bool:
    """The same action again would not help either."""
    def key(a):
        return a["tool"], evidence.arguments(a)
    return bool(action) and any(key(action) == key(row["diagnosis"]["proposedAction"]) for row in rounds)

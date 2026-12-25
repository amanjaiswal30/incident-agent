"""Tells the on-call team when a source stops answering, and when it answers again. It runs all the time and needs no alert, because
without Prometheus there are no alerts."""
import logging
import uuid
from datetime import datetime, timezone

from .gateway import ALL_SOURCES, TOOLS_SERVER, SourceReport
from .metrics import SOURCE_UP
from .settings import seconds

log = logging.getLogger(__name__)
MODEL = "The model"


class SourceWatch:
    def __init__(self, store, gateway, paging, model, notify_after: str):
        self.store, self.gateway, self.paging, self.model = store, gateway, paging, model
        self.notify_after = seconds(notify_after)

    def check(self) -> None:
        if self.model.local:
            self.note(MODEL, self.model.problem())
        else:
            self.store.forget_source(MODEL)  # The setting may have changed while it was down.
        self.update(SourceReport.ask(self.gateway), self.notify_after)

    def tell_now(self, report: SourceReport) -> None:
        """An investigation is about to run without a source, so there is no time to wait whether it comes back."""
        try:
            self.update(report, 0)
        except Exception:
            log.exception("The state of the sources could not be saved")  # The investigation matters more.

    def update(self, report: SourceReport, notify_after: float) -> None:
        if not report.known:
            return
        self.note(TOOLS_SERVER, report.down.get(TOOLS_SERVER))
        if TOOLS_SERVER in report.down:
            return  # Nothing is known about the sources behind it, and pages go through it, so they have to wait.
        for source in ALL_SOURCES:
            self.note(source, report.down.get(source))
        due = self.store.due_notices(notify_after, TOOLS_SERVER)
        for notice in dict.fromkeys(row["notice"] for row in due):
            rows = [row for row in due if row["notice"] == notice]
            names = [row["source"] for row in rows]
            text = "\n".join(f"{row['source']} has not answered since {clock(row['since'])}. {row['reason']}" for row in rows)
            text += ("\n\nNothing can be investigated until the model works again." if MODEL in names else
                     f"\n\nInvestigations run without {'them' if len(rows) > 1 else 'it'} and are marked as DEGRADED.")
            if "Prometheus" in names:
                text += "\nNo alert can fire while Prometheus is down, so new problems stay unnoticed."
            if self.paging.tell_on_call(notice, "Not working: " + ", ".join(names), text):
                self.store.notice_sent(notice)

    def note(self, source: str, reason) -> None:
        SOURCE_UP.labels(source).set(0 if reason else 1)
        if reason:
            self.store.source_down(source, reason)
            return
        ended = self.store.source_up(source)
        if not ended:
            return
        lasted = (datetime.now(timezone.utc) - ended["since"]).total_seconds()
        # Nobody could be told while the tools server was down. A short restart is not worth a message.
        missed = source == TOOLS_SERVER and lasted >= self.notify_after
        if not ended["notice"] and not missed:
            return
        notice = str(uuid.uuid5(uuid.UUID(ended["notice"]), source) if ended["notice"] else uuid.uuid4())
        how_long = "less than a minute" if lasted < 60 else f"{lasted // 60:.0f} min"
        self.paging.tell_on_call(notice, f"Works again: {source}", f"{source} answers again. It did not answer for {how_long}, from "
                                 f"{clock(ended['since'])}." + ("\nNo investigation was possible in that time, and this message could "
                                                                "not be sent earlier." if missed else ""))


def clock(moment: datetime) -> str:
    return moment.strftime("%Y-%m-%dT%H:%M:%SZ")

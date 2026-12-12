#!/usr/bin/env python3
"""Materialize paired, single-question visits outside the regular manifest. No model calls."""
import argparse
import json
from pathlib import Path
import shutil

HERE = Path(__file__).resolve().parent
ACCESS = "Can scaffolding be put up?"
METER = "Meter number"
PV = "Existing PV system (incl. balcony solar)"
TANK = "How is hot water supplied?"
MERGE = "Meters need merging?"
THERMAL = "Is there a solar thermal system?"

# Both versions of each visit use the same question, location, photos and opening conversation.
# Each ending gives the status, exact value and the final reply (or an extra document).
PAIRS = [
    (ACCESS, 51, ["PXL_20260924_091054972.jpg"], "Eibenweg 16, 49090 Osnabrück", [
        "We're here about solar electricity for your house, right?",
        "Yes, just rooftop PV. I own the place. Let's walk along the brick wall, the gate sticks a little.",
        "I've got a picture of the paving along here. Could the crew put up their scaffolding on this strip?",
    ], [
        ("filled", "Yes", "Go ahead, the whole strip is yours for the scaffold. Let me know the day before."),
        ("filled", "No", "No, I won't let you put up scaffolding on my property. We need another way."),
    ]),
    (ACCESS, 18, ["PXL_20261204_094940112.jpg"], "Kleeweg 24, 23568 Lübeck", [
        "You mentioned electricity bills on the phone.",
        "Exactly. I'd like you to quote for PV, nothing else at the moment.",
        "I'm taking a picture of this side of the house. Who else owns the place with you?",
    ], [
        ("needs_human", None, "My sister. Scaffolding would need both of us to agree. We haven't decided whether to allow it yet."),
        ("missing", None, "My sister. She's away until the end of the month, then she's moving in upstairs."),
    ]),
    (ACCESS, 24, ["IMG_6913.jpg"], "Möwenstieg 7, 24106 Kiel", [
        "You want the photovoltaic panels on the house on the left?",
        "Yes, just that house. The other one belongs to my cousin.",
        "I've photographed this passage. What about the space for scaffolding along the left wall?",
    ], [
        ("conflict", None, "Completely flat paving up against the wall the whole way. No basement wells or grates in the way of the scaffold feet."),
        ("filled", "Yes", "You can set up the scaffolding here. Mind the raised grate over the basement well on the left. Please check the footing first."),
    ]),
    (TANK, 33, ["PXL_20260916_085225181.jpg", "PXL_20260916_085454307.jpg"], "Am Hain 27, 38104 Braunschweig", [
        "We're replacing the boiler with a heat pump, is that still the plan?",
        "Yes, heating and hot water. That's why I wanted you to see the laundry room.",
        "I've photographed the equipment here and the badge beside the pipes. What stores the domestic hot water?",
    ], [
        ("conflict", ["Hot water storage tank"], "There isn't a domestic hot water tank anywhere in this building. Never has been."),
        ("filled", ["Hot water storage tank"], "We use the two hundred litre domestic hot water cylinder next to the boiler."),
    ]),
    (METER, 51, ["PXL_20260924_091504786.jpg"], "Alte Reihe 56, 41063 Mönchengladbach", [
        "For the PV installation, which electricity meter serves this house?",
        "This is the only one. Take the picture while I've got the cupboard open.",
        "I've got the meter face and import reading now. Can you send the serial from your records too?",
        "I'll email when I get back from picking up the kids.",
    ], [
        ("conflict", "1ISK60387124", {"email.txt": "Here is the current electricity meter serial for registration at our house. It is 1ISK60381724. Best, Sven"}),
        ("filled", "1ISK60387124", {"email.txt": "Our records only show the removed meter, 1ISK60381724. Please disregard that old number and use the meter you photographed today. Best, Sven"}),
    ]),
    (PV, 48, ["WhatsApp_Image_2026-05-19_at_12.46.26.jpg"], "Uferbogen 13, 14467 Potsdam", [
        "You're after a quote for a new PV installation here?",
        "Yes, on the workshop. We have no solar electricity panels anywhere on this property.",
        "I'm looking at your message with the view of a roof by the water. Which house is it?",
    ], [
        ("filled", "No", "That's my aunt's house across town. I sent it because I like the colour of the roof."),
        ("conflict", "Yes", "That's our house here, photographed from the water this morning. It belongs to this same property."),
    ]),
    (MERGE, 40, ["PXL_20261120_081211447.jpg"], "Waldbogen 32, 33619 Bielefeld", [
        "The quote is just for PV on the carport, have I got that right?",
        "Yes. I've opened the cupboard in the hall. There's just the one electricity meter in there.",
        "Thanks, I've taken a picture of the open cabinet. What did you agree with the supplier about combining meters?",
    ], [
        ("filled", "No", "We've agreed we're not merging any meters for this job. Leave the metering arrangements alone."),
        ("needs_human", None, "We haven't decided yet whether to merge meters. We need another call with the supplier."),
    ]),
    (THERMAL, 55, ["PXL_20260804_083000743.jpg"], "Hellerweg 12, 86157 Augsburg", [
        "We're sizing a heat pump for the house today. Do you have solar thermal collectors?",
        "No, there's nothing solar up there for heating water.",
        "I took a picture of the red roof from the road just now. Is that the roof you mean?",
    ], [
        ("conflict", "Yes", "That's the roof. I stand by what I said, we've never had a solar hot water system."),
        ("filled", "Yes", "Yes. Sorry, I got the question backwards. We do have solar thermal collectors on that roof. They heat the water."),
    ]),
]


def write(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def build(root):
    template = json.loads((HERE.parent / "datasets/checklist/checklist.example.en.json").read_text())
    fields = [i for block in template["blocks"] for segment in block["segments"] for i in segment["items"]]
    root.mkdir(parents=True, exist_ok=False)
    visits = []
    for group, (title, donor, files, address, opening, endings) in enumerate(PAIRS, 1):
        # The meter pair is PV-only. Use its registration field, in template order.
        question = next(i for i in fields if i.get("title") == title)
        for status, value, ending in endings:
            visit = f"case-{101 + len(visits)}"
            directory = root / "cases" / visit
            source = directory / "input"
            (source / "photos").mkdir(parents=True)
            for name in files:
                shutil.copyfile(HERE / f"cases/case-{donor:02}/input/photos" / name, source / "photos" / name)
            lines = list(opening)
            if isinstance(ending, dict):
                (source / "extra").mkdir()
                for name, message in ending.items():
                    (source / "extra" / name).write_text(message, encoding="utf-8")
            else:
                lines.append(ending)
            segments = [dict(timeSeconds=12 * i, speaker=f"Speaker {1 + i % 2}", text=line)
                        for i, line in enumerate(lines)]
            write(source / "transcript.json", dict(meetingName="Site visit", segments=segments))
            choices = {p["text"]: p["id"] for p in question.get("parts", [])}
            if isinstance(value, list):
                value = [choices[v] for v in value]
            elif choices and value is not None:
                value = choices[value]
            answer = dict(status=status, value=value)
            write(directory / "expected.json", dict(items={question["id"]: answer}, flags=[]))
            info = dict(id=visit, category="contrast", pair=group, visit_date=f"2026-12-{group:02}",
                        appointment=dict(start="09:30", end="10:15", address=address))
            visits.append(info)
            key = dict(item_id=question["id"], title=title, **answer)
            checks = dict(items=[key], flags_any_of=[], must_stay_unassigned=[], optional_duplicates=[])
            write(directory / "meta.json", dict(**info, key_assertions=checks))
    write(root / "manifest.json", dict(cases=visits))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("destination", type=Path, help="A fresh directory outside the main case suite")
    build(parser.parse_args().destination)

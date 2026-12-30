"""Pure masked diagnostics proposal. No access, mutation, login, provider, I/O, or dispatch.
Only classify the approved exact QA candidate title in an existing foreground UI tree.
No raw names, IDs, XML, screenshot, descriptions, counts of unrelated records.
Do not infer durable persistence or absence from this diagnostic.
"""
from dataclasses import dataclass
import xml.etree.ElementTree as ET

PACKAGE="com.alroy.pointify.preview"

@dataclass(frozen=True)
class Witness:
    library_context: bool
    empty_panel: bool
    choose_exact: str
    choose_clickable: str
    title_exact: str
    title_clickable: str
    menu_exact: str
    menu_clickable: str
    favorite_exact: str
    favorite_clickable: str
    original_card_predicate: str  # PASS / FAIL / NOT_EVALUATED
    classification: str

def _bucket(values):
    n=sum(1 for _ in values)
    return "ZERO" if n==0 else "ONE" if n==1 else "MULTIPLE"

def classify(tree: ET.Element, exact_title: str, *, library_context: bool, original_card_predicate: str) -> Witness:
    # Caller must independently establish signed foreground and verified exact expanded My designs.
    # No arbitrary record enumeration exported. Bound title to an explicitly approved QA witness.
    if not exact_title.startswith("QA ") or not 1 <= len(exact_title) <= 40:
        raise ValueError("exact QA title required")
    if original_card_predicate not in {"PASS","FAIL","NOT_EVALUATED"}:
        raise ValueError("invalid existing predicate result")
    if not library_context:
        return Witness(False,False,*("ZERO",)*8,"NOT_EVALUATED","UNVERIFIED_CONTEXT")
    native=[n for n in tree.iter("node") if n.get("package")==PACKAGE]
    def matches(key, values):
        return [n for n in native if n.get(key) in values]
    choose=matches("content-desc",{"Choose "+exact_title})
    title=matches("text",{exact_title})
    menu=matches("content-desc",{"Actions for "+exact_title})
    fav=matches("content-desc",{"Favorite "+exact_title,"Remove "+exact_title+" from favorites"})
    def click(nodes):
        return [n for n in nodes if n.get("clickable")=="true" and n.get("enabled")=="true"]
    values=[_bucket(nodes) for pair in (choose,title,menu,fav) for nodes in (pair,click(pair))]
    empty=bool(matches("text",{"Nothing here yet"}))
    if any(values[i]=="MULTIPLE" for i in (0,2,4,6)):
        result="AMBIGUOUS_MULTIPLE_TARGET_CONTROLS"
    elif values[0]=="ONE" and original_card_predicate=="PASS":
        result="TARGET_CARD_STRICT_PREDICATE_PRESENT"
    elif any(values[i]=="ONE" for i in (0,2,4,6)):
        result="TARGET_CONTROL_VISIBLE_STRICT_PREDICATE_NOT_PROVEN"
    elif empty:
        result="EMPTY_PANEL_TARGET_NOT_OBSERVED"
    else:
        result="TARGET_NOT_OBSERVED_IN_VIEWPORT"
    return Witness(True,empty,*values,original_card_predicate,result)

"""Exact OCR comparison shared by the independent audit and the model study."""
import re


def matches(target, values):
    """Allow separate units and labels. Retain leading zeroes, register punctuation and word boundaries."""
    token = re.sub(r'\s+', '', target).casefold()
    if not token:
        return False
    pattern = re.compile(r'(?<![^\W_])(?<!\d[.,])' + re.escape(token) + r'(?![^\W_])(?![.,]\d)')
    for value in values:
        text = value.casefold()
        if pattern.search(text) or re.sub(r'\s+', '', text) == token:
            return True
    return False

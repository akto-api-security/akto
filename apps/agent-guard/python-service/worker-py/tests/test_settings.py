"""settings.is_on: the one reading of an on/off env switch."""

import pytest

from settings import is_on


@pytest.mark.parametrize(
    "value,on",
    [("1", True), ("true", True), (" TRUE ", True), ("Yes", True), ("on", True)]
    + [("", False), (None, False), ("0", False), ("false", False), ("off", False), ("enabled", False)],
)
def test_one_reading_of_an_on_off_switch(value, on):
    assert is_on(value) is on

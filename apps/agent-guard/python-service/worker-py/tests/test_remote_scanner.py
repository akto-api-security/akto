import unittest

from remote_scanner import _shape_success


class TestRemoteAnonymizerResponse(unittest.TestCase):
    def test_missing_sanitized_text_is_rejected(self):
        with self.assertRaises(KeyError):
            _shape_success({"entities_found": []})

    def test_malformed_fields_are_rejected(self):
        for response in (
            {"sanitized_text": {}, "entities_found": []},
            {"sanitized_text": "masked", "entities_found": None},
        ):
            with self.subTest(response=response), self.assertRaises(ValueError):
                _shape_success(response)

    def test_confirmed_anonymization_has_no_error_status(self):
        response = _shape_success({"sanitized_text": "masked", "entities_found": []})
        self.assertEqual(response["sanitized_text"], "masked")
        self.assertEqual(response["details"], {"entities_found": []})

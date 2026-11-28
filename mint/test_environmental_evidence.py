import unittest

from surroundings import Decisions, definitions


class EnvironmentalEvidenceTest(unittest.TestCase):
    def test_shared_table_uses_actual_distinct_model_outputs(self):
        sounds, rules, thresholds = definitions()
        names = {name for name, _ in sounds}
        indices = [index for _, group in sounds for index in group]
        self.assertEqual(len(names), len(sounds))
        self.assertEqual(len(indices), len(set(indices)))
        self.assertTrue(all(0 <= index < 521 for index in indices))
        for _, parts in rules:
            self.assertGreaterEqual(len(parts), 2)
            self.assertTrue(all(part and part <= names for part in parts))
        for name, (sustained, immediate) in thresholds.items():
            self.assertIn(name, names)
            self.assertTrue(0 < sustained <= immediate <= 1)

    def test_confusable_sound_needs_stronger_support(self):
        d = Decisions()
        for _ in range(5):
            self.assertEqual(d.update({"Music": .40}), "")
        self.assertEqual(d.update({"Music": .75}), "")
        self.assertEqual(d.update({"Music": .50}), "Music")

    def test_confirmed_components_must_recur_near_each_other(self):
        d = Decisions()
        for scores in [{"Speech": .93}, {"Speech": .91}, {"Typing": .95}]:
            d.update(scores)
            self.assertEqual(d.situation, "")
        self.assertEqual(d.update({"Typing": .90}), "Typing")
        self.assertEqual(d.situation, "Speech with keyboard activity")
        d.update({})
        self.assertEqual(d.situation, "")
        for _ in range(4):
            d.update({"Typing": .92})
        self.assertEqual(d.situation, "")

    def test_music_alone_never_implies_a_vocal_performance(self):
        d = Decisions()
        for _ in range(5):
            d.update({"Music": .93})
            self.assertEqual(d.situation, "")
        for _ in range(2):
            d.update({"Music": .93, "Singing or rap": .81})
        self.assertEqual(d.situation, "Vocals with music")

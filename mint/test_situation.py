import io
import unittest
from types import SimpleNamespace
from situation import context_for,scan


class SituationTest(unittest.TestCase):
    def test_correction_and_note_stay_distinct(self):
        result=context_for(dict(kind="clip",transcript="I need to go.",correction="We decided to stay.",note="What if we write a poem?",review={}))
        self.assertEqual([r["source"] for r in result],["Your correction","Your note"])
        self.assertEqual(result[0]["items"][0]["quote"],"We decided to stay.")
        self.assertEqual(result[0]["items"][0]["label"],"Possible decision")
        self.assertEqual({r["label"] for r in result[1]["items"]},{"Question","Creative idea"})

    def test_journal_timestamps_and_status(self):
        journal="2026-11-26 14:01:00 Z  [capture status] We need to reconnect\n2026-11-26 14:02:00 Z  Waiting for the proof."
        row=context_for(dict(kind="journal",text=journal))[0]["items"]
        self.assertEqual([(r["stamp"],r["label"]) for r in row],[("14:02:00","Possible obstacle")])
        self.assertEqual(context_for({"kind":"segment"}),[])

    def test_voice_label_is_evidence_context(self):
        groups=context_for(dict(kind="journal",text="2026-11-26 15:01:03 Z  [Voice 2 · Radio · Media] Where did we put the keys?"))
        cue=groups[0]["items"][0]
        self.assertEqual(cue["quote"],"Where did we put the keys?")
        self.assertIn("Radio · Media",cue["stamp"])

    def test_quiet_recording_and_partial_frame(self):
        decoder=SimpleNamespace(start_utt=lambda:None,end_utt=lambda:None,hyp=lambda:None,process_raw=lambda *_:None)
        result=scan(io.BytesIO(bytes(33000)),decoder,600)
        self.assertEqual((result["start"],result["abovePercent"],result["peakDbfs"],result["cues"]),(600,0,None,[]))
        self.assertEqual(result["seconds"],16500/16000)

class SoundEvidenceTest(unittest.TestCase):
    def test_weak_single_window_and_spoken_story(self):
        from surroundings import Decisions
        from situation import story_draft
        d=Decisions()
        self.assertEqual(d.update({"Music":.50}),"")
        self.assertEqual(d.update({"Music":.50,"Typing":.9}),"Typing + Music")
        self.assertEqual(d.update({}),"")
        self.assertEqual(d.update({"Music":.50}),"")
        self.assertEqual(story_draft([{"source":"Sound patterns","items":[{"sound":True,"quote":"Rain"}]}]),"")

class CreativeEvidenceTests(unittest.TestCase):
    def test_attribution_and_performance_never_promote_verse(self):
        from situation import CreativeEvidence
        for words in [
            "Here is the refrain, silver rivers fall",
            "The singer said I just wrote a line silver rivers fall",
            "Here’s a line I just wrote: silver rivers fall, from the lyrics",
            "I just wrote a line of code to fix that",
            "I wrote this song when I was seventeen",
            "I didn't invent a word",
            "I'm writing a new poem for my class tomorrow",
            "I'm drafting a verse about the price of gas",
            "I'm writing a new poem but I haven’t started it yet",
            "I’m drafting a verse if the bus is late",
            "What if tomorrow we go to the library?",
        ]:
            with self.subTest(words=words):
                self.assertIsNone(CreativeEvidence().hear(words,1))
        evidence=CreativeEvidence()
        self.assertIsNone(evidence.hear("I’m quoting my favorite song",1))
        self.assertIsNone(evidence.hear("I just coined a word called brighthush",5))
        self.assertIsNone(evidence.hear("I just wrote a line silver rivers fall",20,singing=True))
        self.assertIsNone(evidence.hear("I’m singing along",25))
        self.assertEqual(evidence.singing(32)[0],"autoperformance")
        self.assertIsNone(evidence.singing(34))
        self.assertIsNone(evidence.hear("She said I'm singing along",50,singing=True))
        self.assertIsNone(evidence.hear("I'm singing along",60))
        self.assertIsNone(evidence.singing(75))

    def test_composing_a_coinage_line_or_revision_and_quoted_evidence(self):
        from situation import CreativeEvidence
        for phrase,kind in [
            ("Here’s a line I just wrote: silver rivers fall","autoline"),
            ("I'm making this up as I go, a lake keeps its own hours","autoline"),
            ("I'm writing a new poem, a lake keeps its own hours","autoline"),
            ("I'm drafting a verse: silver rivers fall","autoline"),
            ("i am drafting the verse it goes a lake keeps its own hours","autoline"),
            ("i am making this up as i ago the streets are singing in the rain","autoline"),
            ("Let me rewrite my last line, a lake keeps its own hours","autorevision"),
            ("I just coined a word called brighthush","autoword"),
        ]:
            with self.subTest(phrase=phrase):
                self.assertEqual(CreativeEvidence().hear(phrase,0),(kind,phrase))
        evidence=CreativeEvidence()
        self.assertIsNone(evidence.hear("I just wrote a line",1))
        self.assertEqual(evidence.hear("It goes silver rivers fall",5)[0],"autoline")
        self.assertIsNone(evidence.hear("I just coined a word",15))
        self.assertIsNone(evidence.hear("what time is it",17))
        self.assertIsNone(evidence.hear("I'm making this up as I go",23))
        self.assertIsNone(evidence.hear("It goes silver rivers fall",35))

    def test_journal_media_source_and_recent_quotes(self):
        from situation import interpret
        labels=lambda lines:{c["label"] for c in interpret(lines)}
        idea="I just coined a new word, brighthush"
        quoted=[("I'm quoting the lyrics","13:01:00 · Voice 1",None)]
        self.assertNotIn("Creative idea",labels(quoted+[(idea,"13:01:09 · Voice 1",None)]))
        self.assertIn("Creative idea",labels(quoted+[(idea,"13:01:09 · Voice 2",None)]))
        self.assertIn("Creative idea",labels(quoted+[(idea,"13:01:28 · Voice 1",None)]))
        self.assertNotIn("Creative idea",labels([(idea,"13:01:09 · Voice 2 · Radio · Media",None)]))
        self.assertEqual(labels([("What if the bus is late?", "",None)]),{"Question"})

    def test_shared_archive_can_filter_review_types(self):
        from recall_web import category_keys
        self.assertEqual(category_keys("Performance"),{"performance"})
        self.assertEqual(category_keys("Possible verse + Performance"),{"unattributed","performance"})
        self.assertEqual(category_keys("Forge Lexicon"),{"coined"})
        self.assertEqual(category_keys("Poem line + Draft revision"),{"verse","revision"})

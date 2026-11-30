from pathlib import Path

from tts_engine import LocalTTSEngine, VOICE_FILE


def main():
    engine = LocalTTSEngine()

    text = "سلام! این اولین آزمایش موتور تبدیل متن به گفتار است."

    output_path = engine.generate(
        text=text,
        output_name="test.wav",
        speaker_wav=VOICE_FILE if VOICE_FILE.exists() else None,
    )

    print(f"صدا ساخته شد: {output_path}")


if __name__ == "__main__":
    main()

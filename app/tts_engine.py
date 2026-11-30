from pathlib import Path
from transformers import pipeline
import soundfile as sf
import torch

ROOT = Path(__file__).resolve().parents[1]

MODEL_DIR = ROOT / "models" / "my-tts-model"
VOICE_FILE = ROOT / "voices" / "speaker.wav"
OUTPUT_DIR = ROOT / "output"

OUTPUT_DIR.mkdir(exist_ok=True)


class LocalTTSEngine:
    def __init__(self, model_dir: Path = MODEL_DIR):
        if not model_dir.exists():
            raise FileNotFoundError(
                f"پوشهٔ مدل پیدا نشد: {model_dir}\n"
                "فایل‌های دانلودشده از Hugging Face را داخل این پوشه بگذار."
            )

        self.model_dir = model_dir

        self.pipeline = pipeline(
            task="text-to-speech",
            model=str(model_dir),
            device=0 if torch.cuda.is_available() else -1,
            trust_remote_code=True,
        )

    def generate(
        self,
        text: str,
        output_name: str = "speech.wav",
        speaker_wav: Path | None = None,
    ) -> Path:
        output_path = OUTPUT_DIR / output_name

        if speaker_wav is not None:
            audio = self.pipeline(
                text,
                forward_params={"speaker_wav": str(speaker_wav)},
            )
        else:
            audio = self.pipeline(text)

        audio_array = audio["audio"]
        sampling_rate = audio["sampling_rate"]

        sf.write(
            file=output_path,
            data=audio_array,
            samplerate=sampling_rate,
        )

        return output_path

# Bundled Face Recognition Model

- **File:** `mobilefacenet.tflite`
- **Architecture:** MobileFaceNet (TensorFlow Lite, float32)
- **Upstream Weights:** `sirius-ai/MobileFaceNet_TF` (Apache License 2.0)
- **TFLite Asset Source:** `MCarlomagno/FaceRecognitionAuth` (`assets/mobilefacenet.tflite`, BSD 3-Clause License)
- **Input Tensor:** `input`, shape `[1, 112, 112, 3]`, dtype `FLOAT32`, RGB channel order
- **Preprocessing:** `(pixel_channel - 128.0f) / 128.0f` (scales `[0, 255]` to approximately `[-1.0, 1.0]`)
- **Output Tensor:** `embeddings`, shape `[1, 192]`, dtype `FLOAT32` (L2-normalized before cosine similarity comparison)
- **Execution:** 100% offline, on-device CPU/NNAPI via TensorFlow Lite Interpreter.

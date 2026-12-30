import com.k2fsa.sherpa.onnx.OnlineSpeechDenoiser;
import com.k2fsa.sherpa.onnx.OnlineSpeechDenoiserConfig;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;

/** Smoke test for the Android AAR. Input/output: mono PCM16 LE, 16 kHz, no WAV header. */
public class DeviceCheck {
    public static void main(String[] args) throws Exception {
        String dir = args[0] + "/";
        byte[] raw = Files.readAllBytes(Paths.get(dir + "input.pcm"));
        for (String name : new String[]{"gtcrn", "dpdfnet2"}) {
            OnlineSpeechDenoiserConfig config = new OnlineSpeechDenoiserConfig();
            config.getModel().setNumThreads(1);
            int shift = 0;
            if (name.equals("gtcrn")) {
                config.getModel().getGtcrn().setModel(dir + "gtcrn_simple.onnx");
            } else {
                config.getModel().getDpdfnet().setModel(dir + "dpdfnet2.onnx");
                shift = 640;
            }
            float[] input = new float[raw.length / 2 + shift];
            ByteBuffer data = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; data.hasRemaining(); i++) input[i] = data.getShort() / 32768f;
            OnlineSpeechDenoiser denoiser = new OnlineSpeechDenoiser(null, config);
            try {
                if (denoiser.getSampleRate() != 16000) throw new AssertionError();
                for (int run = 0; run < 3; run++) {
                    denoiser.reset();
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    long start = System.nanoTime();
                    for (int i = 0; i < input.length; i += 1600) {
                        float[] block = Arrays.copyOfRange(input, i, Math.min(i + 1600, input.length));
                        append(out, denoiser.run(block, 16000).getSamples());
                    }
                    append(out, denoiser.flush().getSamples());
                    if (out.size() != input.length * 2) throw new AssertionError("Wrong length");
                    System.out.println(name + " RTF=" + (System.nanoTime() - start) * 0.000032 / raw.length);
                    Files.write(Paths.get(dir + name + ".pcm"), Arrays.copyOfRange(out.toByteArray(), shift * 2, out.size()));
                }
            } finally {
                denoiser.release();
            }
        }
    }

    private static void append(ByteArrayOutputStream out, float[] samples) {
        for (float sample : samples) {
            if (!Float.isFinite(sample)) throw new AssertionError("Invalid sample");
            int value = Math.max(-32768, Math.min(32767, (int) Math.rint(sample * 32768)));
            out.write(value);
            out.write(value >> 8);
        }
    }
}

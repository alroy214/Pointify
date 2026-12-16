import com.alroy.pointify.designer.RecipeNoise;
import java.io.DataOutputStream;

public final class RecipeNoiseParity {
    private RecipeNoiseParity() {}

    public static void main(String[] args) throws Exception {
        try (DataOutputStream out = new DataOutputStream(System.out)) {
            for (String seed : args) {
                for (float f : RecipeNoise.sample(Long.parseLong(seed))) out.writeFloat(f);
            }
        }
    }
}

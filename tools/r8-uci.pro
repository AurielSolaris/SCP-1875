-keep,allowoptimization class chess.UciMainKt {
    public static void main(java.lang.String[]);
}

# The standalone export has these compile-time annotations and runs without their libraries.
-dontwarn androidx.compose.runtime.internal.StabilityInferred
-dontwarn org.jetbrains.annotations.NotNull
-dontwarn org.jetbrains.annotations.Nullable

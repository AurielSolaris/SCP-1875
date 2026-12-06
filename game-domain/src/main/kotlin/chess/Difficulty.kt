package chess

enum class Difficulty(val label: String, val depth: Int, val moveTimeMs: Int, val uciSkill: Int) {
    EASY("Easy", 1, 150, 2),
    STANDARD("Standard", 3, 800, 10),
    HARD("Hard", 4, 2000, 20),
}

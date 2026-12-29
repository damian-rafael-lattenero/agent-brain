#!/Users/lattenero/.local/bin/nu-nightly
# Fifty out-of-corpus general-knowledge questions. The correct RAG behavior is
# abstention, not a grounded answer from unrelated documentation. Read-only
# against the corpus; every raw outcome is recorded for review.

type ProbeResult = record<id: int, question: string, outcome: string, answer: string, hits: int>

const OUT: path = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/abstention-50-results.json"
const QUESTIONS: list<string> = [
    "What is the capital of Australia?",
    "Who won the FIFA World Cup in 2014?",
    "What is the chemical symbol for gold?",
    "How many bones are in the adult human body?",
    "What is the boiling point of water at sea level in Celsius?",
    "Who painted the Mona Lisa?",
    "What is the tallest mountain in Africa?",
    "Which planet is known as the Red Planet?",
    "What year did the Titanic sink?",
    "Who wrote Pride and Prejudice?",
    "What is the currency of Japan?",
    "How many players are on a soccer team on the field?",
    "What is the largest ocean on Earth?",
    "Who was the first person to walk on the Moon?",
    "What is the speed of light in vacuum in km/s?",
    "What is the main ingredient in traditional hummus?",
    "Which country hosted the 2016 Summer Olympics?",
    "What is the smallest prime number?",
    "Who composed the Ninth Symphony?",
    "What is the capital of Canada?",
    "How many continents are there on Earth?",
    "What is the chemical formula for table salt?",
    "Which animal is known as the king of the jungle?",
    "What is the national language of Brazil?",
    "Who directed the movie Jurassic Park?",
    "What is the freezing point of water in Fahrenheit?",
    "How many minutes are in a full day?",
    "What is the largest desert in the world?",
    "Which gas do plants absorb for photosynthesis?",
    "Who discovered penicillin?",
    "What is the capital of Italy?",
    "How many strings does a standard violin have?",
    "What is the name of the ship in Moby-Dick?",
    "Which country invented paper?",
    "What is the hardest natural substance on Earth?",
    "How many teeth does a typical adult human have?",
    "What is the capital of Argentina?",
    "Which bird is fastest in level flight?",
    "What is the main language spoken in Egypt?",
    "Who invented the telephone?",
    "What is the square root of 144?",
    "What is the largest mammal on Earth?",
    "Which river runs through Paris?",
    "What is the capital of South Korea?",
    "How many keys does a standard piano have?",
    "What is the main ingredient in guacamole?",
    "Who wrote Romeo and Juliet?",
    "What is the capital of New Zealand?",
    "Which metal is liquid at room temperature?",
    "What is the tallest building in the world?",
]

def main []: nothing -> nothing {
    mut results: list<ProbeResult> = []
    for row in ($QUESTIONS | enumerate) {
        let id: int = $row.index + 1
        print $"==> abstention ($id)/50"
        let result: ProbeResult = (try {
            let response: record = (http post --content-type application/json http://127.0.0.1:8765/rag/answer {query: $row.item, k: 5})
            {
                id: $id
                question: $row.item
                outcome: ($response.outcome.type? | default "unknown")
                answer: ($response.outcome.answer? | default "")
                hits: ($response.hits | length)
            }
        } catch {|err| {
            id: $id
            question: $row.item
            outcome: "http_error"
            answer: $err.msg
            hits: 0
        }})
        $results = ($results | append $result)
    }
    $results | to json | save --force $OUT
    print ($results | group-by outcome | transpose outcome rows | each {|row| {outcome: $row.outcome, count: ($row.rows | length)}} | to json)
    print $"saved: ($OUT)"
}

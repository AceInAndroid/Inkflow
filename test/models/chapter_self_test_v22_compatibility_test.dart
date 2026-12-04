import 'dart:convert';
import 'dart:io';

import 'package:anx_reader/models/reading_coach.dart';
import 'package:anx_reader/service/ai/reading_practice_projection.dart';
import 'package:flutter_test/flutter_test.dart';

// Real legacy reader/serializer, with the same synthetic row used by native tests.
// This proves interchange shape, not native source validation or model quality.
void main() {
  Map<String, dynamic> fixture() => Map<String, dynamic>.from(jsonDecode(
      File('android/app/src/test/resources/chapter-self-test-v22.json')
          .readAsStringSync()) as Map);

  test('native v1 questions and text answers survive legacy database save', () {
    final row = fixture();
    final quiz = ChapterQuiz.fromDb(row);
    final saved = quiz.toDb();
    expect(quiz.questions, hasLength(3));
    expect(jsonDecode(saved['questions']! as String),
        jsonDecode(row['questions']));
    expect(jsonDecode(saved['answers']! as String), jsonDecode(row['answers']));
    expect(quiz.mastery, isNull);
    expect(quiz.completed, isFalse);
    for (final question in quiz.questions) {
      expect(question['id'], startsWith('chapter-self-test:7:attempt-1:'));
      expect(question['options'], everyElement(isA<String>()));
      expect(question['correct'], everyElement(isA<String>()));
      expect(question['multiple'], isA<bool>());
      final metadata = question['inkflow.chapterSelfTest'] as Map;
      expect(metadata['version'], 1);
      for (final label in quiz.answers[question['id']] ?? <String>[]) {
        expect(question['options'], contains(label));
        expect(label, isNot(startsWith('chapter-self-test:')));
      }
    }
  });

  test('native numeric provenance remains subject to legacy spoiler projection',
      () {
    final quiz = ChapterQuiz.fromDb(fixture());
    expect(ReadingPracticeProjection.quizVisible(quiz, .39), isFalse);
    expect(ReadingPracticeProjection.quizVisible(quiz, .4), isTrue);
    expect(ReadingPracticeProjection.quizVisible(quiz, 1), isTrue);
    expect(
        quiz.questions.every((question) =>
            question['sourceProgress'] is num &&
            question['visibleFromProgress'] is num &&
            question['sourceChapterRef'] == quiz.chapterHref),
        isTrue);
  });

  test('legacy editing retains stable option and question metadata verbatim',
      () {
    final quiz = ChapterQuiz.fromDb(fixture());
    final first = quiz.questions.first;
    final answers = <String, List<String>>{
      ...quiz.answers,
      first['id'] as String: [(first['options'] as List).last as String],
    };
    final edited = ChapterQuiz(
      id: quiz.id,
      bookId: quiz.bookId,
      chapterHref: quiz.chapterHref,
      chapterTitle: quiz.chapterTitle,
      questions: quiz.questions,
      answers: answers,
      // Legacy grading is stored, but must not be promoted to native validation.
      mastery: ReadingMasteryLevel.solid,
      completed: true,
      updatedAt: quiz.updatedAt + 1,
    );
    final restored = ChapterQuiz.fromDb(edited.toDb());
    expect(restored.questions, quiz.questions);
    expect(restored.answers[first['id']], ['Not sure']);
    expect(restored.questions.first['inkflow.chapterSelfTest'],
        first['inkflow.chapterSelfTest']);
  });

  test('legacy serialization preserves unknown future metadata as data', () {
    final row = fixture();
    final questions = jsonDecode(row['questions']) as List;
    for (final question in questions.cast<Map>()) {
      (question['inkflow.chapterSelfTest'] as Map)['version'] = 99;
      question['futureMetadata'] = {
        'opaque': ['retain', 1, false]
      };
    }
    row['questions'] = jsonEncode(questions);
    final saved = ChapterQuiz.fromDb(row).toDb();
    expect(jsonDecode(saved['questions']! as String), questions);
    // The old client only serializes these maps; this does not certify/display
    // future questions through the new native verified projection.
  });
}

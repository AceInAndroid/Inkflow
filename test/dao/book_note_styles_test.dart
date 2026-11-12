import 'package:anx_reader/dao/book_note.dart';
import 'package:anx_reader/dao/database.dart';
import 'package:anx_reader/models/book_note.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sqflite_common_ffi/sqflite_ffi.dart';

void main() {
  late Database db;
  late BookNoteDao dao;

  setUpAll(sqfliteFfiInit);
  setUp(() async {
    db = await databaseFactoryFfi.openDatabase(inMemoryDatabasePath);
    await db.execute(createNoteSQL);
    await db.execute('ALTER TABLE tb_notes ADD COLUMN reader_note TEXT');
    dao = BookNoteDao(databaseProvider: () async => db);
  });
  tearDown(() => db.close());

  BookNote note(String type, {String? cfi}) => BookNote(
      bookId: 1,
      content: 'A source worth keeping',
      cfi: cfi ?? 'cfi-$type',
      chapter: 'One',
      type: type,
      color: '66CCFF',
      readerNote: 'My original note',
      createTime: DateTime.utc(2026),
      updateTime: DateTime.utc(2026));

  test('known and future underline styles stay in directory and local search',
      () async {
    const types = [
      'highlight',
      'underline',
      'underline.dashed',
      'underline.wavy',
      'underline.future',
    ];
    for (final type in [...types, 'review', 'unrelated.kind']) {
      await dao.save(note(type));
    }
    expect((await dao.selectBookNotesByBookId(1)).map((note) => note.type),
        unorderedEquals(types));
    expect((await dao.searchBookNotes('source')).map((note) => note.type),
        unorderedEquals(types));
    expect((await dao.selectNumberOfNotesAndBooks())['numberOfNotes'],
        types.length);
    final filtered =
        await dao.searchBookNotesAdvanced(types: ['underline.wavy'], bookId: 1);
    expect(filtered.single.type, 'underline.wavy');
    // Explicit filters are bound values, including unknown synchronized types.
    expect(await dao.searchBookNotesAdvanced(types: ["underline' OR 1=1 --"]),
        isEmpty);
  });

  test('changing a future underline keeps its original annotation identity',
      () async {
    final original = note('underline.future');
    final id = await dao.save(original);
    final modified = note('underline.wavy', cfi: original.cfi);
    expect(await dao.save(modified), id);
    final saved = (await dao.selectBookNotesByBookId(1)).single;
    expect(saved.type, 'underline.wavy');
    expect(saved.color, original.color);
    expect(saved.readerNote, original.readerNote);
    expect(BookNote.fromDb(saved.toMap()).toJson(), saved.toJson());
  });
}

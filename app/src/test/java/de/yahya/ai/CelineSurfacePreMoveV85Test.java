package de.yahya.ai;
final class CelineSurfacePreMoveV85Test {
  static int checks;
  static void check(boolean value) { if (!value) throw new AssertionError("check " + (checks+1)); ++checks; }
  public static void main(String[] args) throws Exception {
    CelineSurfaceRetirementV85 s = new CelineSurfaceRetirementV85();
    check(s.prepareMove(1,100)==null);
    s.created(); check(s.ready());
    var a=s.prepareMove(7,100);
    check(a!=null && s.isPreparedMove(a) && s.preparingMove());
    check(!s.ready() && !s.allowsChange());
    check(s.prepareMove(7,100)==null);
    check(!s.authorizeMove(a,10) && !s.consumePreparedDestruction());
    check(!s.acknowledge(a,100));
    check(s.acknowledge(a,99));
    check(!s.authorizeMove(a,100));
    check(s.authorizeMove(a,99));
    check(!s.authorizeMove(a,99) && !s.preparingMove());
    s.invalidateAttachment(); check(s.consumePreparedDestruction());
    check(!s.consumePreparedDestruction() && !s.ready());
    s.created(); check(s.ready());
    var b=s.prepareMove(9,200);
    check(!s.authorizeMove(a,101));
    var c=s.request(10,300);
    check(!s.isPreparedMove(b) && !s.acknowledge(b,120));
    check(s.acknowledge(c,150) && !s.authorizeMove(c,151));
    s.created(); var d=s.prepareMove(11,400);
    s.created(); check(!s.isPreparedMove(d) && !s.authorizeMove(d,350));
    check(!s.ready()); check(s.acknowledge(d,350));
    check(!s.authorizeMove(d,351));
    System.out.println("PASS " + checks + " pre-move assertions (model only)");
  }
}

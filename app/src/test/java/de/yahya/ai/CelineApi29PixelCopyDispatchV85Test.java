package de.yahya.ai;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
public final class CelineApi29PixelCopyDispatchV85Test {
  static int checks;
  static void check(boolean ok,String name){if(!ok)throw new AssertionError(name);checks++;System.out.println("PASS "+name);}
  public static void main(String[] args)throws Exception {
    Thread caller=Thread.currentThread();CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1),finished=new CountDownLatch(1);AtomicReference<Thread> owner=new AtomicReference<>();AtomicBoolean staleRan=new AtomicBoolean();
    try {
      check(CelineApi29PixelCopyDispatchV85.submit(()->{owner.set(Thread.currentThread());entered.countDown();try{release.await();}catch(InterruptedException e){Thread.currentThread().interrupt();}finally{finished.countDown();}}),"first copy accepted without waiting for completion");
      check(entered.await(2,TimeUnit.SECONDS)&&owner.get()!=caller,"copy executes off caller thread");
      check(finished.getCount()==1,"caller can continue watchdog while native copy is blocked");
      check(!CelineApi29PixelCopyDispatchV85.submit(()->staleRan.set(true)),"no queued second copy during native block");
    } finally {release.countDown();}
    check(finished.await(2,TimeUnit.SECONDS),"first native copy finishes independently");
    CountDownLatch next=new CountDownLatch(1);boolean accepted=false;long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);
    while(!accepted&&System.nanoTime()<deadline){accepted=CelineApi29PixelCopyDispatchV85.submit(next::countDown);if(!accepted)Thread.sleep(10);}
    check(accepted&&next.await(2,TimeUnit.SECONDS)&&!staleRan.get(),"fresh later copy accepted, rejected stale copy never executes");
    System.out.println(checks+"/"+checks+" dispatch checks passed; no Android runtime assertion");
  }
}

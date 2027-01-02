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
    Object frame=new Object(), replacement=new Object();
    check(!CelineApi29PixelCopyDispatchV85.holdsStartupFrame(frame,100),"first producer progresses without a copy");
    CelineApi29PixelCopyDispatchV85.Ticket optional=CelineApi29PixelCopyDispatchV85.tryAcquire();
    check(optional!=null&&!CelineApi29PixelCopyDispatchV85.holdsStartupFrame(frame,100),"optional copy never holds producer");
    optional.abandonBeforeDispatch();
    CelineApi29PixelCopyDispatchV85.Ticket startup=CelineApi29PixelCopyDispatchV85.tryAcquire(frame,200);
    check(startup!=null&&CelineApi29PixelCopyDispatchV85.holdsStartupFrame(frame,100),"required startup ticket holds same frame");
    check(!CelineApi29PixelCopyDispatchV85.holdsStartupFrame(replacement,100),"replacement generation never held");
    check(!CelineApi29PixelCopyDispatchV85.holdsStartupFrame(null,100),"no submitted frame never held");
    check(!CelineApi29PixelCopyDispatchV85.holdsStartupFrame(frame,200),"original deadline ends hold even if native copy is blocked");
    check(CelineApi29PixelCopyDispatchV85.tryAcquire(replacement,300)==null,"hold expiry does not release native ticket");
    check(startup.claimCallback(),"callback claimed once");
    startup.callbackFinished();
    check(CelineApi29PixelCopyDispatchV85.holdsStartupFrame(frame,199),"callback alone does not release active native request");
    startup.requestReturned();
    check(!CelineApi29PixelCopyDispatchV85.holdsStartupFrame(frame,199),"both completions release hold");
    startup=CelineApi29PixelCopyDispatchV85.tryAcquire(frame,300);
    startup.requestReturned();
    check(CelineApi29PixelCopyDispatchV85.holdsStartupFrame(frame,250),"native return alone does not release pending callback");
    check(startup.claimCallback(),"return-first callback claimed");startup.callbackFinished();
    check(!CelineApi29PixelCopyDispatchV85.holdsStartupFrame(frame,250),"return-first callback releases hold");
    startup=CelineApi29PixelCopyDispatchV85.tryAcquire(frame,300);startup.abandonBeforeDispatch();
    check(!CelineApi29PixelCopyDispatchV85.holdsStartupFrame(frame,250),"rejected dispatch releases hold");
    check(!CelineApi29PixelCopyDispatchV85.isFreshOptionalSubmission(0,-1),"no optional copy before submission");
    check(CelineApi29PixelCopyDispatchV85.isFreshOptionalSubmission(1,-1),"first submitted frame permits optional copy");
    check(!CelineApi29PixelCopyDispatchV85.isFreshOptionalSubmission(1,1),"same submitted frame is not copied twice");
    check(CelineApi29PixelCopyDispatchV85.isFreshOptionalSubmission(2,1),"next submitted frame permits optional copy");
    check(!CelineApi29PixelCopyDispatchV85.isFreshOptionalSubmission(1,2),"older submission cannot be copied");
    CelineApi29PixelCopyDispatchV85.Ticket window=CelineApi29PixelCopyDispatchV85.tryAcquire();
    check(window!=null&&CelineApi29PixelCopyDispatchV85.tryAcquire()==null,"window copy excludes all direct copies");
    check(!CelineApi29PixelCopyDispatchV85.holdsStartupFrame(frame,100),"window copy does not hold a frame");
    window.requestReturned();
    check(CelineApi29PixelCopyDispatchV85.tryAcquire()==null,"window return does not release pending callback");
    check(window.claimCallback()&&!window.claimCallback(),"window callback exactly once");
    window.callbackFinished();
    window=CelineApi29PixelCopyDispatchV85.tryAcquire();
    check(window!=null,"window completion releases shared copy ticket");
    window.abandonBeforeDispatch();
    System.out.println(checks+"/"+checks+" dispatch checks passed; no Android runtime assertion");
  }
}
